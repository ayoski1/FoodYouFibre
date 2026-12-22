package com.maksimowiczm.foodyou.app.infrastructure.room

import androidx.room.*
import com.maksimowiczm.foodyou.food.infrastructure.room.*
import com.maksimowiczm.foodyou.fooddiary.infrastructure.room.*

@Entity
data class DiaryReceipt(@PrimaryKey val uuid: String, val digest: String, val measurementId: Long)

@Dao
interface TimedImportDao {
    @Query("SELECT * FROM DiaryReceipt WHERE uuid=:id")
    suspend fun receipt(id: String): DiaryReceipt?

    @Query("SELECT * FROM Meal ORDER BY rank")
    suspend fun meals(): List<MealEntity>

    @Query("SELECT * FROM Product ORDER BY id")
    suspend fun products(): List<ProductEntity>

    @Query("SELECT d.name FROM Measurement m JOIN DiaryProduct d ON d.id=m.productId WHERE m.epochDay=:day UNION ALL SELECT name FROM ManualDiaryEntry WHERE dateEpochDay=:day ORDER BY 1")
    suspend fun logged(day: Long): List<String>

    @Insert suspend fun saveProduct(row: ProductEntity): Long
    @Insert suspend fun event(row: FoodEventEntity)
    @Insert suspend fun snapshot(row: DiaryProductEntity): Long
    @Insert suspend fun record(row: MeasurementEntity): Long
    @Insert suspend fun complete(row: DiaryReceipt)
}
