package org.unifiedhub.truly_contacts_write

import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.BinaryMessenger

/**
 * Writing the phone's own contacts as a plugin (truly_contacts_write, the
 * user asked 2026-11-01: truly_device reads only, and whatever needs
 * WRITE_CONTACTS lives here):
 *
 *   trustedmutuals/contacts_write    ContactsWriteChannel.kt: places copied
 *                                    and emptied, duplicates deleted, a
 *                                    Truly Suite ID filed on a contact,
 *                                    Frequently Contacted counts written
 *                                    (with an activity)
 */
class TrulyContactsWritePlugin : FlutterPlugin, ActivityAware {
    private var messenger: BinaryMessenger? = null

    override fun onAttachedToEngine(engine: FlutterPlugin.FlutterPluginBinding) {
        messenger = engine.binaryMessenger
    }

    override fun onDetachedFromEngine(engine: FlutterPlugin.FlutterPluginBinding) {
        messenger = null
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) = attach(binding)

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) = attach(binding)

    override fun onDetachedFromActivityForConfigChanges() {}

    override fun onDetachedFromActivity() {}

    private fun attach(binding: ActivityPluginBinding) {
        val messenger = messenger ?: return
        ContactsWriteChannel(binding.activity).register(messenger)
    }
}
