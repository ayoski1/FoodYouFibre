package com.maksimowiczm.foodyou.app.infrastructure.android

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.*

class TimedDiaryTest {
    private val row=TimedRow("b453762c-0b56-4126-951b-b76019413baa",
        TimedProduct("Test",null,null,Basis(100.0,"ml"),20.0,200.0,
            mapOf("energy_kcal" to 95.0,"protein_g" to null,"fat_g" to null,
                "saturated_fat_g" to null,"carbohydrate_g" to 12.0,"sugars_g" to null,
                "fibre_g" to 2.0,"salt_g" to null),null,null),
        Portion("2025-01-01","09:20","Europe/London","approximate",80.0,"ml","Breakfast"),false)
    private fun parse(c:Portion)=parseTimedFile(Json.encodeToString(
        Batch("0.3","excludes_fibre",listOf(row.copy(consumption=c))))).single()
    @Test fun preservesBasis() {
        val r=parse(row.consumption)
        assertEquals(560,r.minute)
        assertTrue(r.product.isLiquid)
        assertEquals(20.0,r.product.servingWeight)
        assertEquals(95.0,r.product.nutrients.energy)
        assertEquals(12.0,r.product.nutrients.carbohydrates)
        assertEquals(2.0,r.product.nutrients.dietaryFiber)
        assertNull(r.product.nutrients.proteins)
    }
    @Test fun timeSafety() {
        val c=row.consumption
        assertNull(parse(c.copy(time=null,time_precision="unknown")).minute)
        assertFails { parse(c.copy(time="24:01")) }
        assertFails { parse(c.copy(date="2025-03-30",time="01:15")) }
        assertFails { parse(c.copy(date="2025-10-26",time="01:15")) }
        assertFails { parse(c.copy(unit="g")) }
    }
}
