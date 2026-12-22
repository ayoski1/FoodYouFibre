package com.maksimowiczm.foodyou.app.infrastructure.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.maksimowiczm.foodyou.app.infrastructure.room.FoodYouDatabase
import kotlinx.coroutines.*
import org.koin.android.ext.android.inject

class TimedImportActivity : ComponentActivity() {
    private val db:FoodYouDatabase by inject()
    private lateinit var body:LinearLayout
    private val picker=registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        if(it==null) finish() else read(it)
    }

    @Suppress("DEPRECATION")
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        val pad=(20*resources.displayMetrics.density).toInt()
        body=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(pad,2*pad,pad,3*pad)
        }
        setContentView(ScrollView(this).apply { addView(body) })
        val uri=state?.getParcelable<Uri>("file") ?: when(intent.action) {
            Intent.ACTION_SEND -> intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            Intent.ACTION_VIEW -> intent.data
            else -> null
        }
        if(uri!=null) read(uri) else if(state==null) picker.launch(arrayOf("application/json","application/octet-stream","text/plain"))
    }

    private var loaded:Uri?=null
    override fun onSaveInstanceState(out:Bundle) {
        out.putParcelable("file",loaded)
        super.onSaveInstanceState(out)
    }

    private fun message(value:String) {
        body.addView(TextView(this).apply { text=value; textSize=16f; setPadding(0,16,0,16) })
    }

    private fun done(value:String) {
        body.removeAllViews()
        message(value)
        body.addView(Button(this).apply { text="Close"; setOnClickListener { finish() } })
    }

    private fun read(uri:Uri) {
        loaded=uri
        message("Checking diary…")
        lifecycleScope.launch {
            try {
                val preview=withContext(Dispatchers.IO) {
                    require(uri.scheme=="content")
                    val bytes=requireNotNull(contentResolver.openInputStream(uri)).use { input ->
                        val data=ByteArray(65537)
                        var size=0
                        while(size<data.size) {
                            val count=input.read(data,size,data.size-size)
                            if(count<0) break
                            require(count>0)
                            size+=count
                        }
                        require(size<=65536)
                        data.copyOf(size)
                    }
                    db.timedImports().review(parseTimedFile(bytes.decodeToString(throwOnInvalidSequence=true)))
                }
                showRows(preview)
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { done("Could not review this file. Check format 0.3, local times, units and barcodes. Nothing added.") }
        }
    }

    private fun showRows(rows:List<ReviewRow>) {
        body.removeAllViews()
        message("Review diary • ${rows.size} entries\nCheck estimates and untick anything already logged.")
        val checks=rows.map { item ->
            val r=item.data.row
            val c=r.consumption
            val p=item.data.product
            val action=item.blocked ?: if(item.match==null) "New product" else "Reuse ${item.match.name}"
            val check=CheckBox(this).apply {
                text=listOfNotNull("${p.name} · ${c.amount} ${c.unit}",p.brand,
                    "${c.date}  ${c.time ?: "?"}  ${c.time_precision} · ${c.timezone}",
                    item.meal?.name,action,item.warning).joinToString("\n")
                isEnabled=item.blocked==null
                isChecked=isEnabled && item.warning==null
                textSize=16f
            }
            body.addView(check)
            message(listOfNotNull(p.barcode,"Pack ${p.packageWeight ?: "?"} · Serving ${p.servingWeight ?: "?"} ${c.unit}",
                "Per 100 ${c.unit} · ${p.nutrients.energy ?: "?"} kcal · P ${p.nutrients.proteins ?: "?"} · C ${p.nutrients.carbohydrates ?: "?"} · F ${p.nutrients.fats ?: "?"} · Fibre ${p.nutrients.dietaryFiber ?: "?"}",
                p.note).joinToString("\n"))
            check to r.entry_id
        }
        val save=Button(this).apply { text="Add selected entries" }
        body.addView(save)
        body.addView(Button(this).apply { text="Cancel"; setOnClickListener { finish() } })
        save.setOnClickListener {
            val ids=checks.filter { it.first.isChecked && it.first.isEnabled }.map { it.second }.toSet()
            if(ids.isEmpty()) Toast.makeText(this,"Select an entry first",Toast.LENGTH_SHORT).show()
            else {
                body.removeAllViews()
                message("Saving…")
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) { db.commitTimed(rows,ids) }
                        done("Added ${ids.size} entries. Skipped ${rows.size-ids.size}.")
                    } catch(e:CancellationException) { throw e }
                    catch(e:Exception) { done("Import stopped. Reopen the file to check current diary matches.") }
                }
            }
        }
    }
}
