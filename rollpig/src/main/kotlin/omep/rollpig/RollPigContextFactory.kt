package omep.rollpig

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import omep.rollpig.service.RollPigService
import omep.rollpig.store.RollPigStore
import uesugi.spi.Meta
import uesugi.spi.sendMessage
import java.util.*

object RollPigContextFactory {

    fun createFromMeta(
        meta: Meta,
        store: RollPigStore,
        service: RollPigService,
        scope: CoroutineScope,
        isAdmin: Boolean,
    ): RollPigContext {
        val userId = meta.senderId?.toLongOrNull() ?: 0L
        val senderNick = meta.senderId ?: "User"

        return RollPigContext(
            store = store,
            service = service,
            groupId = meta.groupId,
            senderId = userId,
            senderNick = senderNick,
            isAdmin = isAdmin,
            sendMessage = { msg ->
                scope.launch {
                    meta.sendMessage(msg)
                }
            },
            createImage = { bytes ->
                Base64.getEncoder().encodeToString(bytes)
            }
        )
    }
}
