package com.wallper.live.work

import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class ExportJob(
    val id: UUID,
    val footageId: String?,
    val state: State,
    val progress: Float,
    val clipId: String?,
    /** What is being prepared, for the card that stands in for it meanwhile. */
    val title: String? = null,
) {
    enum class State { Running, Succeeded, Failed, Cancelled }
}

class ExportScheduler(private val workManager: WorkManager) {

    fun enqueue(request: ExportRequest): UUID {
        val work = OneTimeWorkRequestBuilder<ClipExportWorker>()
            .setInputData(request.toData())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(TAG)
            .apply { request.footageId?.let { addTag(FOOTAGE_TAG_PREFIX + it) } }
            .addTag(TITLE_TAG_PREFIX + request.title.take(MAX_TITLE))
            .build()
        val name = request.footageId?.let { "export-$it" } ?: "export-${work.id}"
        workManager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, work)
        return work.id
    }

    fun cancel(id: UUID) {
        workManager.cancelWorkById(id)
    }

    val jobs: Flow<List<ExportJob>> = workManager.getWorkInfosByTagFlow(TAG).map { infos ->
        infos.map { info ->
            ExportJob(
                id = info.id,
                footageId = info.tags.firstOrNull { it.startsWith(FOOTAGE_TAG_PREFIX) }?.removePrefix(FOOTAGE_TAG_PREFIX),
                state = when (info.state) {
                    WorkInfo.State.SUCCEEDED -> ExportJob.State.Succeeded
                    WorkInfo.State.FAILED -> ExportJob.State.Failed
                    // Stopped by the person: nothing went wrong.
                    WorkInfo.State.CANCELLED -> ExportJob.State.Cancelled
                    else -> ExportJob.State.Running
                },
                progress = info.progress.getFloat(PROGRESS, 0f),
                clipId = info.outputData.getString(CLIP_ID),
                title = info.tags.firstOrNull { it.startsWith(TITLE_TAG_PREFIX) }?.removePrefix(TITLE_TAG_PREFIX),
            )
        }
    }

    companion object {
        const val TAG = "export"
        private const val FOOTAGE_TAG_PREFIX = "footage:"
        private const val TITLE_TAG_PREFIX = "title:"
        private const val MAX_TITLE = 80
        const val PROGRESS = "progress"
        const val CLIP_ID = "clip_id"
    }
}
