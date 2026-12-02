package com.rishitgoklani.hermes_front_mobile.domain.setup

/** [Permission] is granted from a dialog; [SpecialScreen] only on a page in Android Settings. */
enum class AccessKind { Permission, SpecialScreen }

/** Everything a stock phone's user can grant, in the order worth asking. Nothing here needs root or adb. */
enum class AccessItem(val title: String, val why: String, val kind: AccessKind) {
    Accessibility("Accessibility service", "Lets the bot read the screen, tap, type, take screenshots, and gives you the emergency stop: press volume down three times.", AccessKind.SpecialScreen),
    NotificationAccess("Notification access", "Lets the bot read, answer and dismiss notifications and see what is playing.", AccessKind.SpecialScreen),
    Overlay("Display over other apps", "The floating avatar, captions and drawings over other apps, and opening apps while Deskbot is in the background.", AccessKind.SpecialScreen),
    BatteryOptimisation("Unrestricted battery use", "Keeps listening and the connection to Hermes alive while the screen is off.", AccessKind.SpecialScreen),
    UsageAccess("Usage access", "Screen time per app.", AccessKind.SpecialScreen),
    WriteSettings("Modify system settings", "Screen brightness and other system settings.", AccessKind.SpecialScreen),
    DoNotDisturb("Do Not Disturb access", "Turning Do Not Disturb on and off.", AccessKind.SpecialScreen),
    AllFiles("All files access", "Reading and writing files in shared storage. Without it the bot keeps its files in the app's own folder.", AccessKind.SpecialScreen),
    Microphone("Microphone", "Hearing you: push-to-talk, the wake word and conversations.", AccessKind.Permission),
    Camera("Camera", "Seeing what you show it.", AccessKind.Permission),
    Notifications("Show notifications", "Its status while running, timers and messages from Hermes.", AccessKind.Permission),
    LocalNetwork("Local network", "Reaching a Hermes or a device on your own network.", AccessKind.Permission),
    Location("Location", "Where you are, and routines for places.", AccessKind.Permission),
    Contacts("Contacts", "Finding and adding contacts.", AccessKind.Permission),
    Calendar("Calendar", "Reading and adding events.", AccessKind.Permission),
    Sms("Text messages", "Reading messages and sending one after you say yes.", AccessKind.Permission),
    CallLog("Call log", "Recent and missed calls.", AccessKind.Permission),
    NearbyDevices("Nearby devices", "Bluetooth and Wi-Fi devices nearby.", AccessKind.Permission),
    Media("Photos, videos and audio", "Finding your media files.", AccessKind.Permission),
    PhysicalActivity("Physical activity", "The step counter sensor.", AccessKind.Permission),
}

enum class AccessState {
    Granted, Missing,
    /** This Android version has no such switch. */
    NotNeeded,
}

data class AccessStatus(val item: AccessItem, val state: AccessState)

/** Port: what the phone has granted, and how to ask for the rest. Never assumes secure-settings or root. */
interface PhoneAccessPort {
    fun state(item: AccessItem): AccessState
    /** The runtime permissions to request for a [AccessKind.Permission] item; empty for screens. */
    fun permissions(item: AccessItem): List<String>
    /** Opens the settings page for [item] (the app's own info page for a permission). False when no page could be opened. */
    fun open(item: AccessItem): Boolean
    /** The app's info page: where Android 13+ hides "Allow restricted settings" for apps installed outside a store. */
    fun openAppInfo(): Boolean
}

/** Use case: the live status of everything that applies to this phone. */
class ReadPhoneAccess(private val phone: PhoneAccessPort) {
    operator fun invoke(): List<AccessStatus> = AccessItem.entries.map { AccessStatus(it, phone.state(it)) }.filter { it.state != AccessState.NotNeeded }
}
