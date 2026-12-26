// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.jit

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object JitRenewalWork {
  private const val TAG = "jit-session-renewal"
  internal const val ID = "certificate-id"
  private fun name(id: String) = "$TAG-$id"

  fun schedule(context: Context, session: Session, replace: Boolean = false) {
    // Only a certificate fingerprint is persisted in WorkManager, never the response,
    // session, bearer or key. WorkManager restores work after reboot/process death.
    val id = session.renewalId
    val request = OneTimeWorkRequestBuilder<JitRenewalWorker>()
        .setInputData(workDataOf(ID to id))
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setInitialDelay(renewalDelay(session.auth.expires), TimeUnit.SECONDS)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .addTag(TAG).build()
    WorkManager.getInstance(context).enqueueUniqueWork(name(id),
        if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
  }

  fun retire(context: Context, session: Session) {
    WorkManager.getInstance(context).cancelUniqueWork(name(session.renewalId))
  }

  fun cancel(context: Context) {
    WorkManager.getInstance(context).cancelAllWorkByTag(TAG)
  }
}

class JitRenewalWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val id = inputData.getString(JitRenewalWork.ID) ?: return Result.success()
    return try {
      val result = withContext(Dispatchers.Main.immediate) { JitLink.renew(id) }
      if (result == RenewalResult.RETRY) Result.retry() else Result.success()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // No exception or response content is logged or returned in work output.
      Result.retry()
    }
  }
}
