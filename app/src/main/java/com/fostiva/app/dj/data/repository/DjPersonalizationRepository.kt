package com.fostiva.app.dj.data.repository

import com.fostiva.app.dj.data.dao.DjPersonalizationDao
import com.fostiva.app.dj.data.dao.DjWorldModelStateDao
import com.fostiva.app.dj.data.entity.DjPersonalizationEntity
import com.fostiva.app.dj.data.entity.DjWorldModelStateEntity
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DjPersonalizationRepository @Inject constructor(
    private val personalizationDao: DjPersonalizationDao,
    private val worldModelStateDao: DjWorldModelStateDao,
    private val logger: DjLogger,
) {
    suspend fun getPersonalization(): DjPersonalizationEntity? =
        withContext(Dispatchers.IO) { personalizationDao.get() }

    suspend fun savePersonalization(entity: DjPersonalizationEntity) = withContext(Dispatchers.IO) {
        personalizationDao.save(entity)
        logger.logDb("UPSERT", "dj_personalization", "updateCount=${entity.updateCount} poids=${entity.weightsJson}")
    }

    suspend fun resetPersonalization() = withContext(Dispatchers.IO) {
        personalizationDao.reset()
        logger.logDb("DELETE", "dj_personalization", "réinitialisation demandée par l'utilisateur")
    }

    suspend fun getWorldModelState(): DjWorldModelStateEntity? =
        withContext(Dispatchers.IO) { worldModelStateDao.get() }

    suspend fun saveWorldModelState(entity: DjWorldModelStateEntity) = withContext(Dispatchers.IO) {
        worldModelStateDao.save(entity)
        logger.logDb("UPSERT", "dj_world_model_state", "sessionStartedAt=${entity.sessionStartedAt}")
    }
}