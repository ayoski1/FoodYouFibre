package com.maksimowiczm.foodyou.app.infrastructure.android

import com.maksimowiczm.foodyou.app.infrastructure.room.*
import com.maksimowiczm.foodyou.common.domain.measurement.MeasurementType
import com.maksimowiczm.foodyou.common.infrastructure.room.*
import com.maksimowiczm.foodyou.food.infrastructure.room.*
import com.maksimowiczm.foodyou.fooddiary.domain.entity.EatingTime
import com.maksimowiczm.foodyou.fooddiary.infrastructure.room.*
import java.security.MessageDigest
import java.time.*
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable internal data class Batch(val schema_version:String, val carbohydrate_basis:String,
    val entries:List<TimedRow>, val status:String?=null)

@Serializable internal data class TimedRow(val entry_id:String, val product:TimedProduct,
    val consumption:Portion, val review_required:Boolean)

@Serializable internal data class Portion(val date:String, val time:String?=null, val timezone:String,
    val time_precision:String, val amount:Double, val unit:String, val meal:String)

@Serializable internal data class Basis(val amount:Double, val unit:String)

@Serializable internal data class TimedProduct(val name:String, val brand:String?, val barcode:String?,
    val basis:Basis, val serving_amount:Double?, val package_amount:Double?,
    val nutrients:Map<String,Double?>, val source_url:String?, val notes:String?) {
    fun entity():ProductEntity {
        require(name.isNotBlank() && name.length <= 200 && (brand?.length ?: 0) <= 120)
        require(basis.amount==100.0 && basis.unit in listOf("g","ml"))
        require(listOfNotNull(serving_amount,package_amount).all { it in 0.001..1000000.0 })
        require(source_url==null || java.net.URI(source_url).let { it.scheme=="https" && it.host!=null })
        if (barcode!=null) {
            require(barcode.length in listOf(8,12,13,14) && barcode.all { it in '0'..'9' })
            require(barcode.reversed().mapIndexed { i,d -> d.digitToInt() * if(i%2==0) 1 else 3 }.sum()%10==0)
        }
        val n=nutrients
        require(n.keys==setOf("energy_kcal","protein_g","fat_g","saturated_fat_g",
            "carbohydrate_g","sugars_g","fibre_g","salt_g"))
        require(n.all { (k,v) -> v==null || (v>=0 && v<=when {
            k=="energy_kcal" -> 2000.0
            basis.unit=="ml" -> 200.0
            else -> 100.0
        }) })
        val values=Nutrients(n["energy_kcal"],n["protein_g"],n["fat_g"],n["saturated_fat_g"],
            null,null,null,null,null,n["carbohydrate_g"],n["sugars_g"],null,n["fibre_g"],
            null,null,n["salt_g"],null,null)
        return ProductEntity(name=name,brand=brand,barcode=barcode,nutrients=values,
            vitamins=Vitamins(vitaminAMicro=null,vitaminB1Milli=null,vitaminB2Milli=null,vitaminB3Milli=null,vitaminB5Milli=null,vitaminB6Milli=null,vitaminB7Micro=null,vitaminB9Micro=null,vitaminB12Micro=null,vitaminCMilli=null,vitaminDMicro=null,vitaminEMilli=null,vitaminKMicro=null),minerals=Minerals(manganeseMilli=null,magnesiumMilli=null,potassiumMilli=null,calciumMilli=null,copperMilli=null,zincMilli=null,sodiumMilli=null,ironMilli=null,phosphorusMilli=null,seleniumMicro=null,iodineMicro=null,chromiumMicro=null),
            packageWeight=package_amount,servingWeight=serving_amount,note=notes,
            sourceType=FoodSourceType.User,sourceUrl=source_url,isLiquid=basis.unit=="ml")
    }
}

internal data class CheckedRow(val row:TimedRow,val product:ProductEntity,val day:Long,
    val minute:Int?,val digest:String)

internal fun parseTimedFile(raw:String):List<CheckedRow> {
    val file=Json.decodeFromString<Batch>(raw)
    require(file.schema_version=="0.3" && file.carbohydrate_basis=="excludes_fibre")
    require(file.entries.size in 1..100 && file.entries.distinctBy { it.entry_id }.size==file.entries.size)
    return file.entries.map { r ->
        require(UUID.fromString(r.entry_id).toString()==r.entry_id)
        val c=r.consumption
        require(c.amount in 0.001..1000000.0 && c.unit==r.product.basis.unit)
        val date=LocalDate.parse(c.date)
        require(c.timezone in ZoneId.getAvailableZoneIds())
        val minute=c.time?.let {
            require(it.matches(Regex("[0-9]{2}:[0-9]{2}")) && c.time_precision in listOf("reported","approximate"))
            val local=date.atTime(LocalTime.parse(it))
            require(ZoneId.of(c.timezone).rules.getValidOffsets(local).size==1) { "Ambiguous or missing local time on $date" }
            local.hour*60+local.minute
        }
        require(minute!=null || c.time_precision=="unknown")
        val canonical=r.copy(product=r.product.copy(nutrients=r.product.nutrients.toSortedMap()))
        val hash=MessageDigest.getInstance("SHA-256").digest(Json.encodeToString(canonical).toByteArray())
        CheckedRow(r,r.product.entity(),date.toEpochDay(),minute,hash.joinToString("") { "%02x".format(it) })
    }
}

private fun key(s:String?)=s.orEmpty().lowercase().replace(Regex("[^\\p{L}\\p{N}]"),"")
internal data class ReviewRow(val data:CheckedRow,val meal:MealEntity?,val match:ProductEntity?,
    val warning:String?,val blocked:String?)

private fun MealEntity.containsMinute(m:Int):Boolean {
    val start=fromHour*60+fromMinute
    val end=toHour*60+toMinute
    return if(start<end) m in start until end else m>=start || m<end
}

internal suspend fun TimedImportDao.review(rows:List<CheckedRow>):List<ReviewRow> {
    val catalog=products()
    val slots=meals()
    val days=rows.map { it.day }.distinct().associateWith { logged(it) }
    return rows.map { r ->
        val p=r.product
        fun same(q:ProductEntity)=if(p.barcode!=null && q.barcode!=null) p.barcode==q.barcode
            else key(p.name)==key(q.name) && key(p.brand)==key(q.brand)
        fun compatible(q:ProductEntity)=p.nutrients==q.nutrients && p.isLiquid==q.isLiquid &&
            p.packageWeight==q.packageWeight && p.servingWeight==q.servingWeight &&
            (p.barcode==null || p.barcode==q.barcode)
        val choices=catalog.filter(::same)
        val match=choices.singleOrNull()
        val receipt=receipt(r.row.entry_id)
        val meal=r.minute?.let { m -> slots.singleOrNull { it.containsMinute(m) }
            ?: slots.singleOrNull { key(it.name)==key(r.row.consumption.meal) } }
        val block=when {
            receipt!=null -> if(receipt.digest==r.digest) "Already imported" else "ID conflict — existing entry protected"
            r.minute==null -> "Pending a time"
            meal==null -> "No unique meal slot"
            choices.size>1 -> "Multiple saved matches — resolve first"
            match!=null && !compatible(match) -> "Saved product differs — check nutrition, barcode and weights"
            rows.any { same(it.product) && !compatible(it.product) } -> "Conflicting products in file"
            else -> null
        }
        val possible=days.getValue(r.day).filter { key(it).contains(key(p.name)) || key(p.name).contains(key(it)) }
        val warn=when {
            possible.isNotEmpty() -> "Possible diary duplicate: "+possible.joinToString()
            rows.count { it.day==r.day && it.minute==r.minute && same(it.product) }>1 -> "Repeated in this file"
            r.row.review_required -> "Check estimates"
            else -> null
        }
        ReviewRow(r,meal,match,warn,block)
    }
}

internal suspend fun FoodYouDatabase.commitTimed(preview:List<ReviewRow>, selected:Set<String>) {
    withTransaction {
        val dao=timedImports()
        check(dao.review(preview.map { it.data })==preview) { "Diary changed. Reopen and review." }
        val now=Instant.now().epochSecond
        val added=mutableListOf<ProductEntity>()
        for (item in preview.filter { it.data.row.entry_id in selected }) {
            check(item.blocked==null)
            val r=item.data
            val c=r.row.consumption
            val p=item.match ?: r.product
            if(item.match==null && added.none { q -> if(p.barcode!=null) q.barcode==p.barcode
                else key(q.name)==key(p.name) && key(q.brand)==key(p.brand) }) {
                val id=dao.saveProduct(p)
                dao.event(FoodEventEntity(type=FoodEventType.Imported,epochSeconds=now,productId=id,recipeId=null))
                added.add(p)
            }
            val label=listOfNotNull(p.name,p.brand?.let { "($it)" }).joinToString(" ")
            val note=listOfNotNull(r.product.note,"${c.date} ${c.time} ${c.timezone} (${c.time_precision}) · ${c.meal}").joinToString("\n")
            val snapshot=dao.snapshot(DiaryProductEntity(name=label,nutrients=p.nutrients,vitamins=p.vitamins,
                minerals=p.minerals,packageWeight=p.packageWeight,servingWeight=p.servingWeight,
                isLiquid=p.isLiquid,sourceType=p.sourceType,sourceUrl=p.sourceUrl,note=note))
            val id=dao.record(MeasurementEntity(mealId=requireNotNull(item.meal).id,epochDay=r.day,
                productId=snapshot,recipeId=null,measurement=if(p.isLiquid) MeasurementType.Milliliter else MeasurementType.Gram,
                quantity=c.amount,createdAt=now,updatedAt=now,eatingTime=EatingTime(requireNotNull(r.minute))))
            dao.complete(DiaryReceipt(r.row.entry_id,r.digest,id))
        }
    }
}
