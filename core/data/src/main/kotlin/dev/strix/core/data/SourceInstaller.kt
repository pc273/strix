package dev.strix.core.data

import dev.strix.core.common.result.StrixResult
import dev.strix.core.data.credentials.SecureCredentialStore
import dev.strix.core.model.StreamSourceConfig
import javax.inject.Inject

/** Publish the replacement catalogue only when its settings have also been saved. */
class SourceInstaller
    @Inject
    constructor(
        private val repository: ChannelRepositoryImpl,
        private val receiver: SecureCredentialStore,
    ) {
        class Failure(
            val savingCredentials: Boolean,
        ) : Exception()

        suspend fun install(source: StreamSourceConfig): Int {
            var token: String? = null
            val result =
                repository.refreshFrom(source) {
                    if (receiver.receive(source) !is StrixResult.Success) throw Failure(savingCredentials = true)
                    token = receiver.stagedToken()
                }
            if (result !is StrixResult.Success) throw Failure(savingCredentials = false)
            receiver.publicationCommitted(token)
            return result.value
        }
    }
