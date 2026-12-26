package com.agxdarkroom.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface NegativeDao {
    @Query("SELECT * FROM negatives WHERE deletedAtMs IS NULL ORDER BY capturedAtMs DESC")
    fun observeAll(): Flow<List<NegativeEntity>>

    @Query("SELECT * FROM negatives WHERE deletedAtMs IS NULL ORDER BY capturedAtMs DESC LIMIT 1")
    fun observeLatest(): Flow<NegativeEntity?>

    @Query("SELECT COUNT(*) FROM negatives WHERE deletedAtMs IS NULL")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM negatives WHERE deletedAtMs IS NULL ORDER BY capturedAtMs DESC")
    suspend fun getAllSync(): List<NegativeEntity>

    @Query("SELECT * FROM negatives WHERE deletedAtMs IS NOT NULL ORDER BY deletedAtMs DESC")
    fun observeTrashed(): Flow<List<NegativeEntity>>

    @Query("SELECT COUNT(*) FROM negatives WHERE deletedAtMs IS NOT NULL")
    fun observeTrashedCount(): Flow<Int>

    @Query("SELECT * FROM negatives WHERE deletedAtMs IS NOT NULL ORDER BY deletedAtMs DESC")
    suspend fun getAllTrashedSync(): List<NegativeEntity>

    @Query("SELECT * FROM negatives WHERE deletedAtMs IS NOT NULL AND deletedAtMs <= :cutoffMs")
    suspend fun getExpiredTrashedSync(cutoffMs: Long): List<NegativeEntity>

    @Query("UPDATE negatives SET deletedAtMs = :deletedAtMs WHERE id = :id")
    suspend fun setDeletedAt(id: Long, deletedAtMs: Long?)

    @Query("SELECT * FROM negatives WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): NegativeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: NegativeEntity): Long

    @Query("UPDATE negatives SET isPinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("UPDATE negatives SET autoDevelopStatus = :status, exportedHeicUri = :heicUri, thumbnailPath = COALESCE(:thumbPath, thumbnailPath) WHERE id = :id")
    suspend fun updateDevelopResult(id: Long, status: String, heicUri: String?, thumbPath: String?)

    @Query(
        """
        UPDATE negatives
        SET negativeThumbPath = COALESCE(:negativeThumbPath, negativeThumbPath),
            positiveThumbPath = COALESCE(:positiveThumbPath, positiveThumbPath),
            thumbnailPath = COALESCE(:negativeThumbPath, :positiveThumbPath, thumbnailPath),
            autoDevelopStatus = CASE
                WHEN autoDevelopStatus = 'DEVELOPED' THEN 'DEVELOPED'
                ELSE 'VIRTUAL_ROLL'
            END
        WHERE id = :id
        """
    )
    suspend fun updateThumbnails(
        id: Long,
        negativeThumbPath: String?,
        positiveThumbPath: String?
    )

    @Query(
        """
        UPDATE negatives
        SET stockId = :stockId,
            wbMode = :wbMode,
            exposureEv = :exposureEv,
            halationStrength = :halationStrength,
            grainStrength = :grainStrength,
            tempShiftK = :tempShiftK,
            tintShift = :tintShift,
            enlargerC = :enlargerC,
            enlargerM = :enlargerM,
            enlargerY = :enlargerY,
            cropFactor = :cropFactor,
            emulsionMode = :emulsionMode,
            lensProfileId = :lensProfileId,
            opticalStopF = :opticalStopF,
            aspectRatioMode = :aspectRatioMode,
            pushPullStops = :pushPullStops,
            bleachBypass = :bleachBypass,
            blackPoint = :blackPoint,
            dateStampMode = :dateStampMode,
            dateStampFormat = :dateStampFormat,
            dateStampCustomYear = :dateStampCustomYear,
            rotateQuarterTurns = :rotateQuarterTurns,
            flipHorizontal = :flipHorizontal,
            straightenDegrees = :straightenDegrees,
            cropLeft = :cropLeft,
            cropTop = :cropTop,
            cropRight = :cropRight,
            cropBottom = :cropBottom,
            vignetteStrength = :vignetteStrength
        WHERE id = :id
        """
    )
    suspend fun updateRecipe(
        id: Long,
        stockId: Int,
        wbMode: Int,
        exposureEv: Float,
        halationStrength: Float,
        grainStrength: Float,
        tempShiftK: Float,
        tintShift: Float,
        enlargerC: Float,
        enlargerM: Float,
        enlargerY: Float,
        cropFactor: Float,
        emulsionMode: Int,
        lensProfileId: Int,
        opticalStopF: Float,
        aspectRatioMode: Int = 0,
        pushPullStops: Float = 0.0f,
        bleachBypass: Float = 0.0f,
        blackPoint: Float = 0.0f,
        dateStampMode: Int = 0,
        dateStampFormat: Int = 0,
        dateStampCustomYear: Int = 1998,
        rotateQuarterTurns: Int = 0,
        flipHorizontal: Boolean = false,
        straightenDegrees: Float = 0.0f,
        cropLeft: Float = 0.0f,
        cropTop: Float = 0.0f,
        cropRight: Float = 1.0f,
        cropBottom: Float = 1.0f,
        vignetteStrength: Float = 0.0f
    )

    @Query("UPDATE negatives SET exportedHeicUri = :heicUri, autoDevelopStatus = :status WHERE id = :id")
    suspend fun updateExportedHeic(
        id: Long,
        heicUri: String,
        status: String = NegativeEntity.STATUS_DEVELOPED
    )

    @Query(
        """
        UPDATE negatives
        SET width = CASE WHEN width <= 0 AND :width > 0 THEN :width ELSE width END,
            height = CASE WHEN height <= 0 AND :height > 0 THEN :height ELSE height END,
            exposureTimeSec = CASE WHEN exposureTimeSec <= 0 AND :exposureTimeSec > 0 THEN :exposureTimeSec ELSE exposureTimeSec END,
            iso = CASE WHEN iso <= 0 AND :iso > 0 THEN :iso ELSE iso END,
            fNumber = CASE WHEN fNumber <= 0 AND :fNumber > 0 THEN :fNumber ELSE fNumber END,
            focalLengthMm = CASE WHEN focalLengthMm <= 0 AND :focalLengthMm > 0 THEN :focalLengthMm ELSE focalLengthMm END
        WHERE id = :id
        """
    )
    suspend fun backfillCaptureExifIfMissing(
        id: Long,
        width: Int,
        height: Int,
        exposureTimeSec: Float,
        iso: Int,
        fNumber: Float,
        focalLengthMm: Float
    )

    @Query("DELETE FROM negatives WHERE id = :id")
    suspend fun deleteById(id: Long)
}
