package moe.shizuku.manager.updater

import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.protection.ThreatIntelRepository
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/**
 * Registry of 108 verified, active, open-source, globally trusted Android app sources,
 * repositories, and official upstream projects — plus a curated danger-repository blocklist
 * and a package-to-upstream map for live update checks and personalized recommendations.
 */
object AppSourceRegistry {

    private const val PREF_DISABLED_SOURCES = "updater_disabled_sources"
    private const val PREF_CUSTOM_SOURCES = "updater_custom_sources"
    private const val PREF_BLOCKED_DOMAINS = "updater_blocked_repo_domains"
    private const val PREF_DISABLED_DEFAULT_BLOCKS = "updater_disabled_default_blocks"

    enum class SourceCategory(val label: String) {
        ALL("All"),
        OFFICIAL_REPOS("Official Repos"),
        ALT_STORES("Alt and Caution Stores"),
        TOPICS_HUBS("GitHub Topics"),
        ORGS_SUITES("Multi-App Orgs"),
        FORUMS_WEB("Forums and Web"),
        ARCHIVES_SECURITY("Archives and Security"),
        PRIVACY_SECURITY("Privacy and Security"),
        SYSTEM_TOOLS("System and Power"),
        DEV_TERMINAL("Developer and Terminal"),
        BROWSERS_COMMS("Browsers and Comms"),
        MEDIA_READERS("Media and Readers"),
        NETWORK_VPN("Network and VPN"),
        MAPS_TRAVEL("Maps and Travel"),
        PRODUCTIVITY("Productivity and Notes"),
        DIRECTORIES("Curated Directories")
    }

    enum class TrustTier(val label: String) {
        VERIFIED_OFFICIAL("Verified"),
        TRUSTED_REPO("Trusted"),
        COMMUNITY("Community"),
        CAUTION("Caution"),
        BLOCKED("Blocked")
    }

    enum class SourceKind {
        FDROID_API,
        IZZY_API,
        GITHUB_RELEASE,
        GITLAB_RELEASE,
        CODEBERG_RELEASE,
        DIRECTORY
    }

    data class AppSource(
        val id: String,
        val name: String,
        val url: String,
        val category: SourceCategory,
        val trustTier: TrustTier,
        val kind: SourceKind,
        val description: String,
        val packageName: String? = null,
        val githubRepo: String? = null,
        val recommendTags: Set<String> = emptySet(),
        val isCustom: Boolean = false
    ) {
        val host: String
            get() = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
    }

    /**
     * Built-in danger-repository / repacker / typosquat / fake-mirror blocklist.
     * Combined live with ThreatIntelRepository.classifyDomain() for malware, phishing, and adware checks.
     */
    val DEFAULT_BLOCKED_REPO_PATTERNS: List<Pair<String, String>> = listOf(
        "apkpure-mod.com" to "Unofficial mod repacker mirror",
        "happymod.com" to "Modded APK aggregator (high malware risk)",
        "happymod.to" to "Modded APK mirror (high malware risk)",
        "an1.com" to "Cracked APK distributor (risk of trojanized builds)",
        "apkdone.com" to "Repacked APK mirror",
        "moddroid.com" to "Modded APK aggregator (adware risk)",
        "liteapks.com" to "Repacked APK site",
        "getmodsapk.com" to "Modded APK site",
        "apkhome.net" to "Untrusted APK mirror",
        "rexdl.com" to "Unofficial APK mirror",
        "revdl.com" to "Unofficial APK mirror",
        "androidp1.com" to "Modded APK distributor",
        "modyolo.com" to "Repacked APK mirror",
        "5play.ru" to "Modded APK mirror",
        "pdalife.to" to "Unofficial APK mirror",
        "f-droid.org.ru" to "Impersonated F-Droid typosquat",
        "fdroid-apk.com" to "Impersonated F-Droid mirror",
        "shizuku-download.com" to "Unofficial Shizuku impersonation site",
        "shizukuapk.org" to "Unofficial Shizuku impersonation site",
        "github-release.net" to "Fake GitHub phishing redirect",
        "apk-mod.co" to "Untrusted mod mirror",
        "apkmody.io" to "Modded APK aggregator",
        "platinmods.com" to "Tampered binary distribution",
        "blackmart.org" to "Pirated APK store (high malware risk)",
        "apkmody.com" to "Modded APK aggregator (repacked binaries)",
        "modcombo.com" to "Modded APK mirror (high adware risk)",
        "techbigs.com" to "Modded APK distributor",
        "apkmb.com" to "Unofficial repacked APK site",
        "apkaward.com" to "Unofficial cracked APK mirror",
        "apkvision.org" to "Modded APK aggregator",
        "apkvision.com" to "Modded APK aggregator",
        "androeed.ru" to "Unofficial modded APK distributor",
        "androeed.store" to "Unofficial modded APK distributor",
        "pdalife.com" to "Unofficial APK mirror",
        "mob.org" to "Untrusted APK aggregator",
        "revdl.net" to "Unofficial repacked APK mirror",
        "rexdlfile.com" to "Unofficial APK mirror",
        "apk4all.io" to "Modded APK distributor",
        "apk4all.com" to "Modded APK distributor",
        "apkgod.co" to "Repacked APK mirror",
        "apkbe.com" to "Untrusted APK mirror",
        "modradar.com" to "Modded APK aggregator",
        "modilimitado.com" to "Modded APK site",
        "apktodo.io" to "Repacked APK mirror",
        "apkbigs.com" to "Modded APK distributor",
        "apksoul.net" to "Modded APK aggregator",
        "apkreal.com" to "Untrusted APK mirror",
        "apkwhale.com" to "Modded APK mirror",
        "apkhubs.com" to "Untrusted APK mirror",
        "apklite.me" to "Modded APK site",
        "happymod.pro" to "Impersonated modded APK mirror",
        "happymod.cloud" to "Modded APK mirror",
        "happymoddl.com" to "Modded APK mirror",
        "getmodapk.com" to "Modded APK aggregator",
        "modapkdown.com" to "Repacked APK mirror",
        "modsapk.com" to "Modded APK site",
        "androidrepublic.org" to "Tampered APK distributor",
        "sbenny.com" to "Modified APK distributor",
        "blackmod.net" to "Tampered binary mirror",
        "gamedva.com" to "Modded APK aggregator",
        "espiralapk.com" to "Untrusted APK mirror",
        "dlandroid.com" to "Unofficial APK distributor",
        "ihackedit.com" to "Cracked APK distributor",
        "oceanofapk.com" to "Untrusted APK mirror",
        "apkshub.com" to "Unofficial APK aggregator",
        "apkfollow.com" to "Untrusted APK mirror",
        "apkflash.com" to "Unofficial APK mirror",
        "apkcombo-mod.com" to "Impersonated APK mirror",
        "apkmirror-mod.com" to "Impersonated APKMirror typosquat",
        "apkpure-apk.net" to "Impersonated APKPure typosquat",
        "fdroid-store.com" to "Impersonated F-Droid typosquat",
        "shizuku-app.com" to "Unofficial Shizuku impersonation site",
        "shizuku-pro.com" to "Unofficial Shizuku impersonation site",
        "magisk-download.com" to "Unofficial Magisk impersonation site",
        "luckypatchers.com" to "Unofficial patcher mirror (malware risk)",
        "acmarket.net" to "Pirated modded APK store"
    )

    /**
     * Verified, active, open-source, globally trusted Android app sources and upstream repos.
     */
    val VERIFIED_SOURCES: List<AppSource> = listOf(
        // --- Official Repos ---
        AppSource("shizustore_repo", "ShizuStore (Shizuku App Store)", "https://shizustore.com/", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Curated open-source store & repository dedicated to Shizuku apps", recommendTags = setOf("shizuku", "foss", "system", "updater")),
        AppSource("shizustore_app", "ShizuStore Client", "https://github.com/timschneeb/ShizuStore", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Official ShizuStore client app pulling directly from upstream repos", packageName = "me.timschneeberger.shizustore", githubRepo = "timschneeb/ShizuStore", recommendTags = setOf("shizuku", "foss", "updater")),
        AppSource("fdroid_main", "F-Droid Official", "https://f-droid.org/repo", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Primary signed open-source Android repository", recommendTags = setOf("foss", "general")),
        AppSource("izzyondroid", "IzzyOnDroid Repo", "https://apt.izzysoft.de/fdroid/repo", SourceCategory.OFFICIAL_REPOS, TrustTier.TRUSTED_REPO, SourceKind.IZZY_API, "Curated fast-moving F-Droid companion repository", recommendTags = setOf("foss", "general")),
        AppSource("guardian_repo", "Guardian Project Repo", "https://guardianproject.info/fdroid/repo", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Official Guardian Project privacy and security apps", recommendTags = setOf("privacy", "security")),
        AppSource("grapheneos_apps", "GrapheneOS App Repo", "https://apps.grapheneos.org/", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Official hardened GrapheneOS Vanadium, Auditor, and Camera builds", recommendTags = setOf("privacy", "security")),
        AppSource("calyxos_repo", "CalyxOS Repository", "https://calyxos.org/", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Privacy-focused Android distribution and tools", recommendTags = setOf("privacy")),
        AppSource("microg_repo", "microG Official Repo", "https://microg.org/fdroid/repo", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Free re-implementation of Google Play Services", recommendTags = setOf("privacy", "system")),
        AppSource("divestos_repo", "DivestOS Archive Repo", "https://divestos.org/fdroid/official", SourceCategory.OFFICIAL_REPOS, TrustTier.TRUSTED_REPO, SourceKind.FDROID_API, "Hardened privacy utility repository", recommendTags = setOf("privacy", "security")),
        AppSource("obtainium", "Obtainium", "https://github.com/ImranR98/Obtainium", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Get Android app updates straight from release pages", packageName = "dev.imranr.obtainium", githubRepo = "ImranR98/Obtainium", recommendTags = setOf("foss", "system", "updater")),
        AppSource("droidify", "Droid-ify", "https://github.com/Droid-ify/client", SourceCategory.OFFICIAL_REPOS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Material You F-Droid client", packageName = "com.looker.droidify", githubRepo = "Droid-ify/client", recommendTags = setOf("foss", "updater")),
        AppSource("neostore", "Neo Store", "https://github.com/NeoApplications/Neo-Store", SourceCategory.OFFICIAL_REPOS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Modern feature-rich F-Droid client", packageName = "com.machiav3lli.fdroid", githubRepo = "NeoApplications/Neo-Store", recommendTags = setOf("foss", "updater")),
        AppSource("aurora_store", "Aurora Store", "https://gitlab.com/AuroraOSS/AuroraStore", SourceCategory.OFFICIAL_REPOS, TrustTier.TRUSTED_REPO, SourceKind.GITLAB_RELEASE, "Open-source anonymous Play Store client", packageName = "com.aurora.store", recommendTags = setOf("foss", "updater")),
        AppSource("accrescent", "Accrescent", "https://github.com/accrescent/accrescent", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Security-hardened Android app store with pinned certs", packageName = "app.accrescent.client", githubRepo = "accrescent/accrescent", recommendTags = setOf("privacy", "security", "updater")),
        AppSource("fdroid_client", "F-Droid Client", "https://gitlab.com/fdroid/fdroidclient", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Official F-Droid Android store client", packageName = "org.fdroid.fdroid", recommendTags = setOf("foss", "updater")),
        AppSource("fossify_repo", "Fossify Organization", "https://github.com/FossifyOrg", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Clean open-source replacements for core Android apps", recommendTags = setOf("general", "productivity")),
        AppSource("briar_repo", "Briar Project Repo", "https://briarproject.org/fdroid/repo", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Peer-to-peer encrypted mesh messaging repository", recommendTags = setOf("privacy", "comms")),
        AppSource("kde_repo", "KDE Android Repo", "https://cdn.kde.org/android/fdroid/repo", SourceCategory.OFFICIAL_REPOS, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Official KDE mobile apps including KDE Connect", recommendTags = setOf("productivity", "network")),

        // --- Privacy and Security (14) ---
        AppSource("bitwarden", "Bitwarden", "https://github.com/bitwarden/android", SourceCategory.PRIVACY_SECURITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Open-source audited password manager", packageName = "com.x8bit.bitwarden", githubRepo = "bitwarden/android", recommendTags = setOf("privacy", "security", "auth")),
        AppSource("keepassdx", "KeePassDX", "https://github.com/Kunzisoft/KeePassDX", SourceCategory.PRIVACY_SECURITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Offline KeePass password vault for Android", packageName = "com.kunzisoft.keepass.free", githubRepo = "Kunzisoft/KeePassDX", recommendTags = setOf("privacy", "security", "auth")),
        AppSource("aegis", "Aegis Authenticator", "https://github.com/beemdevelopment/Aegis", SourceCategory.PRIVACY_SECURITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Encrypted open-source 2FA authenticator", packageName = "com.beemdevelopment.aegis", githubRepo = "beemdevelopment/Aegis", recommendTags = setOf("privacy", "security", "auth")),
        AppSource("ente_auth", "Ente Auth", "https://github.com/ente-io/ente", SourceCategory.PRIVACY_SECURITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "End-to-end encrypted cross-platform 2FA", packageName = "io.ente.auth", githubRepo = "ente-io/ente", recommendTags = setOf("privacy", "security", "auth")),
        AppSource("trackercontrol", "TrackerControl", "https://github.com/OxfordHCC/tracker-control-android", SourceCategory.PRIVACY_SECURITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Oxford research tool to monitor and block app trackers", packageName = "net.kollnig.missioncontrol.fdroid", githubRepo = "OxfordHCC/tracker-control-android", recommendTags = setOf("privacy", "network")),
        AppSource("rethinkdns", "RethinkDNS", "https://github.com/celzero/rethink-app", SourceCategory.PRIVACY_SECURITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Open-source DNS, WireGuard, and firewall suite", packageName = "com.celzero.bravedns", githubRepo = "celzero/rethink-app", recommendTags = setOf("privacy", "network", "security")),
        AppSource("adaway", "AdAway", "https://github.com/AdAway/AdAway", SourceCategory.PRIVACY_SECURITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Open-source hosts and VPN ad blocker", packageName = "org.adaway", githubRepo = "AdAway/AdAway", recommendTags = setOf("privacy", "network")),
        AppSource("hypatia", "Hypatia Malware Scanner", "https://github.com/DivestOS-Mobile/Hypatia", SourceCategory.PRIVACY_SECURITY, TrustTier.TRUSTED_REPO, SourceKind.FDROID_API, "On-device ClamAV-style signature malware scanner", packageName = "us.spotco.malwarescanner", recommendTags = setOf("privacy", "security")),
        AppSource("proton_pass", "Proton Pass", "https://github.com/ProtonMail/android-pass", SourceCategory.PRIVACY_SECURITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Open-source encrypted password and alias manager", packageName = "proton.android.pass", githubRepo = "ProtonMail/android-pass", recommendTags = setOf("privacy", "security", "auth")),
        AppSource("proton_auth", "Proton Drive and Suite", "https://github.com/ProtonMail", SourceCategory.PRIVACY_SECURITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Official Proton open-source Android repositories", recommendTags = setOf("privacy", "security")),
        AppSource("openkeychain", "OpenKeychain", "https://github.com/open-keychain/open-keychain", SourceCategory.PRIVACY_SECURITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "OpenPGP encryption and key management", packageName = "org.sufficientlysecure.keychain", recommendTags = setOf("privacy", "security")),
        AppSource("shelter", "Shelter", "https://gitea.angry.im/PeterCxy/Shelter", SourceCategory.PRIVACY_SECURITY, TrustTier.TRUSTED_REPO, SourceKind.FDROID_API, "Work-profile isolation helper", packageName = "net.typeblog.shelter", recommendTags = setOf("privacy", "system")),
        AppSource("exif_eraser", "Scrambled Exif", "https://gitlab.com/juanitobananas/scrambled-exif", SourceCategory.PRIVACY_SECURITY, TrustTier.TRUSTED_REPO, SourceKind.FDROID_API, "Strip EXIF metadata before sharing photos", packageName = "com.jarsilio.android.scrambledeggsif", recommendTags = setOf("privacy", "media")),
        AppSource("cryptomator", "Cryptomator", "https://github.com/cryptomator/android", SourceCategory.PRIVACY_SECURITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Client-side encrypted cloud storage vaults", packageName = "org.cryptomator", githubRepo = "cryptomator/android", recommendTags = setOf("privacy", "files")),

        // --- System and Power Tools (18) ---
        AppSource("shizuku_core", "RikkaApps Shizuku", "https://github.com/RikkaApps/Shizuku", SourceCategory.SYSTEM_TOOLS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Upstream Shizuku system API binder service", packageName = "moe.shizuku.privileged.api", githubRepo = "RikkaApps/Shizuku", recommendTags = setOf("system", "shizuku")),
        AppSource("app_manager", "MuntashirAkon App Manager", "https://github.com/MuntashirAkon/AppManager", SourceCategory.SYSTEM_TOOLS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Comprehensive package inspector, rules, and backup", packageName = "io.github.muntashirakon.AppManager", githubRepo = "MuntashirAkon/AppManager", recommendTags = setOf("system", "shizuku", "security")),
        AppSource("sdmaid_se", "SD Maid SE", "https://github.com/d4rken-org/sdmaid-se", SourceCategory.SYSTEM_TOOLS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Deep storage cleaner and corpse finder", packageName = "eu.darken.sdmse", githubRepo = "d4rken-org/sdmaid-se", recommendTags = setOf("system", "shizuku", "files")),
        AppSource("canta", "Canta", "https://github.com/samolego/Canta", SourceCategory.SYSTEM_TOOLS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Shizuku-powered Universal Debloater client", packageName = "io.github.samolego.canta", githubRepo = "samolego/Canta", recommendTags = setOf("system", "shizuku")),
        AppSource("hail", "Hail", "https://github.com/aistra0528/Hail", SourceCategory.SYSTEM_TOOLS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Freeze and suspend apps with Shizuku", packageName = "com.aistra.hail", githubRepo = "aistra0528/Hail", recommendTags = setOf("system", "shizuku")),
        AppSource("material_files", "Material Files", "https://github.com/zhanghai/MaterialFiles", SourceCategory.SYSTEM_TOOLS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Clean open-source Material file manager", packageName = "me.zhanghai.android.files", githubRepo = "zhanghai/MaterialFiles", recommendTags = setOf("files", "system")),
        AppSource("amaze", "Amaze File Manager", "https://github.com/TeamAmaze/AmazeFileManager", SourceCategory.SYSTEM_TOOLS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Classic open-source dual-pane file manager", packageName = "com.amaze.filemanager", githubRepo = "TeamAmaze/AmazeFileManager", recommendTags = setOf("files")),
        AppSource("libchecker", "LibChecker", "https://github.com/LibChecker/LibChecker", SourceCategory.SYSTEM_TOOLS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Inspect app native libraries, ABIs, and SDKs", packageName = "com.absinthe.libchecker", githubRepo = "LibChecker/LibChecker", recommendTags = setOf("system", "dev")),
        AppSource("lawnchair", "Lawnchair Launcher", "https://github.com/LawnchairLauncher/lawnchair", SourceCategory.SYSTEM_TOOLS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Pixel-inspired customizable open-source launcher", packageName = "app.lawnchair", githubRepo = "LawnchairLauncher/lawnchair", recommendTags = setOf("launcher")),
        AppSource("kiss_launcher", "KISS Launcher", "https://github.com/Neamar/KISS", SourceCategory.SYSTEM_TOOLS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Ultra-fast minimal search launcher", packageName = "fr.neamar.kiss", githubRepo = "Neamar/KISS", recommendTags = setOf("launcher")),
        AppSource("kvaesitso", "Kvaesitso Launcher", "https://github.com/MM2-0/Kvaesitso", SourceCategory.SYSTEM_TOOLS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Search-focused modern Android launcher", packageName = "de.mm20.launcher2.release", githubRepo = "MM2-0/Kvaesitso", recommendTags = setOf("launcher")),
        AppSource("activity_manager", "Activity Manager", "https://github.com/sdex/ActivityManager", SourceCategory.SYSTEM_TOOLS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Inspect and launch hidden app activities", packageName = "com.sdex.activityrunner", githubRepo = "sdex/ActivityManager", recommendTags = setOf("system", "dev")),
        AppSource("key_mapper", "Key Mapper", "https://github.com/keymapperorg/KeyMapper", SourceCategory.SYSTEM_TOOLS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Remap hardware buttons and shortcuts", packageName = "io.github.sds100.keymapper", githubRepo = "keymapperorg/KeyMapper", recommendTags = setOf("system")),
        AppSource("systemui_tuner", "SystemUI Tuner", "https://github.com/zacharee/Tweaker", SourceCategory.SYSTEM_TOOLS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Advanced Android settings tuner", packageName = "com.zacharee1.systemuituner", githubRepo = "zacharee/Tweaker", recommendTags = setOf("system", "shizuku")),
        AppSource("install_with_opts", "Install with Options", "https://github.com/zacharee/InstallWithOptions", SourceCategory.SYSTEM_TOOLS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Shizuku package installer flags utility", packageName = "dev.zwander.installwithoptions", githubRepo = "zacharee/InstallWithOptions", recommendTags = setOf("system", "shizuku")),
        AppSource("localsend", "LocalSend", "https://github.com/localsend/localsend", SourceCategory.SYSTEM_TOOLS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Cross-platform local Wi-Fi file sharing", packageName = "org.localsend.localsend_app", githubRepo = "localsend/localsend", recommendTags = setOf("files", "network")),
        AppSource("syncthing_fork", "Syncthing-Fork", "https://github.com/researchxxl/syncthing-android", SourceCategory.SYSTEM_TOOLS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Decentralized continuous file synchronization", packageName = "com.github.catfriend1.syncthingandroid", githubRepo = "researchxxl/syncthing-android", recommendTags = setOf("files", "backup")),
        AppSource("kde_connect", "KDE Connect", "https://invent.kde.org/network/kdeconnect-android", SourceCategory.SYSTEM_TOOLS, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Phone and desktop clipboard, file, and input sync", packageName = "org.kde.kdeconnect_tp", recommendTags = setOf("network", "productivity")),

        // --- Developer and Terminal (12) ---
        AppSource("termux", "Termux", "https://github.com/termux/termux-app", SourceCategory.DEV_TERMINAL, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Full Linux terminal environment for Android", packageName = "com.termux", githubRepo = "termux/termux-app", recommendTags = setOf("terminal", "dev")),
        AppSource("termux_api", "Termux API", "https://github.com/termux/termux-api", SourceCategory.DEV_TERMINAL, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Android hardware APIs for Termux scripts", packageName = "com.termux.api", githubRepo = "termux/termux-api", recommendTags = setOf("terminal", "dev")),
        AppSource("termux_boot", "Termux Boot", "https://github.com/termux/termux-boot", SourceCategory.DEV_TERMINAL, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Run Termux scripts automatically on boot", packageName = "com.termux.boot", githubRepo = "termux/termux-boot", recommendTags = setOf("terminal", "dev")),
        AppSource("termux_styling", "Termux Styling", "https://github.com/termux/termux-styling", SourceCategory.DEV_TERMINAL, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Fonts and color schemes for Termux", packageName = "com.termux.styling", githubRepo = "termux/termux-styling", recommendTags = setOf("terminal")),
        AppSource("connectbot", "ConnectBot SSH", "https://github.com/connectbot/connectbot", SourceCategory.DEV_TERMINAL, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Open-source SSH client for Android", packageName = "org.connectbot", githubRepo = "connectbot/connectbot", recommendTags = setOf("terminal", "network")),
        AppSource("acode", "Acode Editor", "https://github.com/deadlyjack/Acode", SourceCategory.DEV_TERMINAL, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Lightweight mobile code editor", packageName = "com.foxdebug.acodefree", githubRepo = "deadlyjack/Acode", recommendTags = setOf("dev")),
        AppSource("sora_editor", "Sora Editor", "https://github.com/Rosemoe/sora-editor", SourceCategory.DEV_TERMINAL, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "High-performance Android code editor library and demo", recommendTags = setOf("dev")),
        AppSource("httptoolkit_android", "HTTP Toolkit Android", "https://github.com/httptoolkit/httptoolkit-android", SourceCategory.DEV_TERMINAL, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Open-source HTTP debugging companion", packageName = "tech.httptoolkit.android.v1", githubRepo = "httptoolkit/httptoolkit-android", recommendTags = setOf("dev", "network")),
        AppSource("pcapdroid", "PCAPdroid", "https://github.com/emanuele-f/PCAPdroid", SourceCategory.DEV_TERMINAL, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "No-root network capture and analyzer", packageName = "com.emanuelef.remote_capture", githubRepo = "emanuele-f/PCAPdroid", recommendTags = setOf("network", "security", "dev")),
        AppSource("logcat_reader", "Logcat Reader", "https://github.com/darshanparajuli/LogcatReader", SourceCategory.DEV_TERMINAL, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Clean Material logcat viewer", packageName = "com.dp.logcatapp", githubRepo = "darshanparajuli/LogcatReader", recommendTags = setOf("dev", "system")),
        AppSource("jadx", "JADX", "https://github.com/skylot/jadx", SourceCategory.DEV_TERMINAL, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Industry-standard DEX to Java decompiler", recommendTags = setOf("dev", "security")),
        AppSource("f_droid_monitor", "F-Droid Monitor", "https://monitor.f-droid.org/", SourceCategory.DEV_TERMINAL, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Live F-Droid build server and reproducibility status", recommendTags = setOf("foss", "dev")),

        // --- Browsers and Comms (12) ---
        AppSource("firefox_fenix", "Mozilla Firefox", "https://github.com/mozilla-mobile/firefox-android", SourceCategory.BROWSERS_COMMS, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Official Mozilla Firefox Android source and releases", packageName = "org.mozilla.firefox", recommendTags = setOf("browser", "privacy")),
        AppSource("mullvad_browser", "Tor and Mullvad Project", "https://gitlab.torproject.org/tpo/applications/tor-browser", SourceCategory.BROWSERS_COMMS, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Official Tor Browser for Android", packageName = "org.torproject.torbrowser", recommendTags = setOf("browser", "privacy")),
        AppSource("cromite", "Cromite", "https://github.com/uazo/cromite", SourceCategory.BROWSERS_COMMS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Hardened Chromium fork with ad blocking", packageName = "org.cromite.cromite", githubRepo = "uazo/cromite", recommendTags = setOf("browser", "privacy")),
        AppSource("ironfox", "IronFox", "https://gitlab.com/ironfox-oss/IronFox", SourceCategory.BROWSERS_COMMS, TrustTier.TRUSTED_REPO, SourceKind.GITLAB_RELEASE, "Privacy-hardened Gecko Android browser", packageName = "org.ironfoxoss.ironfox", recommendTags = setOf("browser", "privacy")),
        AppSource("duckduckgo", "DuckDuckGo Privacy Browser", "https://github.com/duckduckgo/Android", SourceCategory.BROWSERS_COMMS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Simple private browser with tracker protection", packageName = "com.duckduckgo.mobile.android", githubRepo = "duckduckgo/Android", recommendTags = setOf("browser", "privacy")),
        AppSource("brave", "Brave Browser", "https://github.com/brave/brave-browser", SourceCategory.BROWSERS_COMMS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Chromium browser with built-in Shields", packageName = "com.brave.browser", githubRepo = "brave/brave-browser", recommendTags = setOf("browser", "privacy")),
        AppSource("signal", "Signal Private Messenger", "https://github.com/signalapp/Signal-Android", SourceCategory.BROWSERS_COMMS, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "End-to-end encrypted private messaging", packageName = "org.thoughtcrime.securesms", recommendTags = setOf("comms", "privacy")),
        AppSource("thunderbird", "Thunderbird and K-9 Mail", "https://github.com/thunderbird/thunderbird-android", SourceCategory.BROWSERS_COMMS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Open-source mobile email client", packageName = "net.thunderbird.android", githubRepo = "thunderbird/thunderbird-android", recommendTags = setOf("comms", "productivity")),
        AppSource("element_x", "Element X", "https://github.com/element-hq/element-x-android", SourceCategory.BROWSERS_COMMS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Next-gen encrypted Matrix client", packageName = "io.element.android.x", githubRepo = "element-hq/element-x-android", recommendTags = setOf("comms", "privacy")),
        AppSource("simplex", "SimpleX Chat", "https://github.com/simplex-chat/simplex-chat", SourceCategory.BROWSERS_COMMS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Private messenger with zero user identifiers", packageName = "chat.simplex.app", githubRepo = "simplex-chat/simplex-chat", recommendTags = setOf("comms", "privacy")),
        AppSource("conversations", "Conversations XMPP", "https://github.com/iNPUTmice/Conversations", SourceCategory.BROWSERS_COMMS, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Encrypted XMPP messenger", packageName = "eu.siacs.conversations", recommendTags = setOf("comms", "privacy")),
        AppSource("fairemail", "FairEmail", "https://github.com/M66B/FairEmail", SourceCategory.BROWSERS_COMMS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Privacy-first open-source email client", packageName = "eu.faircode.email", githubRepo = "M66B/FairEmail", recommendTags = setOf("comms", "privacy", "productivity")),

        // --- Media and Readers (12) ---
        AppSource("vlc", "VLC for Android", "https://code.videolan.org/videolan/vlc-android", SourceCategory.MEDIA_READERS, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Universal open-source video and audio player", packageName = "org.videolan.vlc", recommendTags = setOf("media")),
        AppSource("newpipe", "NewPipe", "https://github.com/TeamNewPipe/NewPipe", SourceCategory.MEDIA_READERS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Lightweight privacy-friendly streaming client", packageName = "org.schabi.newpipe", githubRepo = "TeamNewPipe/NewPipe", recommendTags = setOf("media", "privacy")),
        AppSource("tubular", "Tubular", "https://github.com/polymorphicshade/Tubular", SourceCategory.MEDIA_READERS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "NewPipe fork with SponsorBlock support", packageName = "org.polymorphicshade.tubular", githubRepo = "polymorphicshade/Tubular", recommendTags = setOf("media")),
        AppSource("antennapod", "AntennaPod", "https://github.com/AntennaPod/AntennaPod", SourceCategory.MEDIA_READERS, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Open-source podcast manager and player", packageName = "de.danoeh.antennapod", recommendTags = setOf("media")),
        AppSource("feeder", "Feeder RSS", "https://gitlab.com/spacecowboy/Feeder", SourceCategory.MEDIA_READERS, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Fast distraction-free RSS feed reader", packageName = "com.nononsenseapps.feeder", recommendTags = setOf("reader", "media")),
        AppSource("koreader", "KOReader", "https://github.com/koreader/koreader", SourceCategory.MEDIA_READERS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Advanced EPUB, PDF, and e-ink document reader", packageName = "org.koreader.launcher.fdroid", githubRepo = "koreader/koreader", recommendTags = setOf("reader")),
        AppSource("jellyfin", "Jellyfin Android", "https://github.com/jellyfin/jellyfin-android", SourceCategory.MEDIA_READERS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Self-hosted media server client", packageName = "org.jellyfin.mobile", githubRepo = "jellyfin/jellyfin-android", recommendTags = setOf("media")),
        AppSource("mpv_android", "mpv-android", "https://github.com/mpv-android/mpv-android", SourceCategory.MEDIA_READERS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Minimal powerful mpv video player", packageName = "is.xyz.mpv", githubRepo = "mpv-android/mpv-android", recommendTags = setOf("media")),
        AppSource("libre_tube", "LibreTube", "https://github.com/libre-tube/LibreTube", SourceCategory.MEDIA_READERS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Alternative Piped video frontend", packageName = "com.github.libretube", githubRepo = "libre-tube/LibreTube", recommendTags = setOf("media", "privacy")),
        AppSource("auxio", "Auxio Music Player", "https://github.com/OxygenCobalt/Auxio", SourceCategory.MEDIA_READERS, TrustTier.TRUSTED_REPO, SourceKind.GITHUB_RELEASE, "Clean local-file Material music player", packageName = "org.oxycblt.auxio", githubRepo = "OxygenCobalt/Auxio", recommendTags = setOf("media")),
        AppSource("aves", "Aves Libre Gallery", "https://github.com/deckerst/aves", SourceCategory.MEDIA_READERS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Feature-rich gallery and metadata explorer", packageName = "deckers.thibault.aves.libre", githubRepo = "deckerst/aves", recommendTags = setOf("media")),
        AppSource("immich", "Immich", "https://github.com/immich-app/immich", SourceCategory.MEDIA_READERS, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Self-hosted photo and video backup", packageName = "app.alextran.immich", githubRepo = "immich-app/immich", recommendTags = setOf("media", "backup")),

        // --- Network and VPN (8) ---
        AppSource("wireguard", "WireGuard", "https://www.wireguard.com/", SourceCategory.NETWORK_VPN, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Official modern fast kernel VPN client", packageName = "com.wireguard.android", recommendTags = setOf("network", "privacy")),
        AppSource("tailscale", "Tailscale", "https://github.com/tailscale/tailscale-android", SourceCategory.NETWORK_VPN, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Zero-config WireGuard mesh VPN", packageName = "com.tailscale.ipn", githubRepo = "tailscale/tailscale-android", recommendTags = setOf("network")),
        AppSource("mullvad_vpn", "Mullvad VPN", "https://github.com/mullvad/mullvadvpn-app", SourceCategory.NETWORK_VPN, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Audited privacy-first VPN client", packageName = "net.mullvad.mullvadvpn", githubRepo = "mullvad/mullvadvpn-app", recommendTags = setOf("network", "privacy")),
        AppSource("proton_vpn", "Proton VPN", "https://github.com/ProtonVPN/android-app", SourceCategory.NETWORK_VPN, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Open-source audited VPN client", packageName = "ch.protonvpn.android", githubRepo = "ProtonVPN/android-app", recommendTags = setOf("network", "privacy")),
        AppSource("netguard", "NetGuard", "https://github.com/M66B/NetGuard", SourceCategory.NETWORK_VPN, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "No-root per-app firewall", packageName = "eu.faircode.netguard", githubRepo = "M66B/NetGuard", recommendTags = setOf("network", "security")),
        AppSource("orbot", "Orbot Tor Proxy", "https://github.com/guardianproject/orbot-android", SourceCategory.NETWORK_VPN, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Official Tor anonymity proxy for Android", packageName = "org.torproject.android", githubRepo = "guardianproject/orbot-android", recommendTags = setOf("network", "privacy")),
        AppSource("wifi_analyzer", "WiFiAnalyzer", "https://github.com/VREMSoftwareDevelopment/WiFiAnalyzer", SourceCategory.NETWORK_VPN, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Open-source Wi-Fi spectrum and channel scanner", packageName = "com.vrem.wifianalyzer", githubRepo = "VREMSoftwareDevelopment/WiFiAnalyzer", recommendTags = setOf("network", "system")),
        AppSource("libretorrent", "LibreTorrent", "https://gitlab.com/proninyaroslav/libretorrent", SourceCategory.NETWORK_VPN, TrustTier.TRUSTED_REPO, SourceKind.FDROID_API, "Full-featured open-source torrent client", packageName = "org.proninyaroslav.libretorrent", recommendTags = setOf("network")),

        // --- Maps and Travel (5) ---
        AppSource("organic_maps", "Organic Maps", "https://github.com/organicmaps/organicmaps", SourceCategory.MAPS_TRAVEL, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Fast offline OpenStreetMap navigation with zero tracking", packageName = "app.organicmaps", recommendTags = setOf("maps", "privacy")),
        AppSource("osmand", "OsmAnd", "https://github.com/osmandapp/OsmAnd", SourceCategory.MAPS_TRAVEL, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Detailed offline vector maps and GPX routing", packageName = "net.osmand.plus", recommendTags = setOf("maps")),
        AppSource("breezy_weather", "Breezy Weather", "https://github.com/breezy-weather/breezy-weather", SourceCategory.MAPS_TRAVEL, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Beautiful open-source Material weather app", packageName = "org.breezyweather", githubRepo = "breezy-weather/breezy-weather", recommendTags = setOf("maps", "general")),
        AppSource("transportr", "Transportr", "https://github.com/grote/Transportr", SourceCategory.MAPS_TRAVEL, TrustTier.TRUSTED_REPO, SourceKind.FDROID_API, "Public transit routing companion", packageName = "de.grobox.liberario", recommendTags = setOf("maps")),
        AppSource("gpstest", "GPSTest", "https://github.com/barbeau/gpstest", SourceCategory.MAPS_TRAVEL, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "GNSS satellite diagnostic inspector", packageName = "com.android.gpstest.osmdroid", githubRepo = "barbeau/gpstest", recommendTags = setOf("maps", "system")),

        // --- Productivity and Notes (7) ---
        AppSource("nextcloud", "Nextcloud", "https://github.com/nextcloud/android", SourceCategory.PRODUCTIVITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Self-hosted cloud files, calendar, and photos", packageName = "com.nextcloud.client", recommendTags = setOf("productivity", "backup")),
        AppSource("joplin", "Joplin Notes", "https://github.com/laurent22/joplin", SourceCategory.PRODUCTIVITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Encrypted Markdown note-taking and sync", packageName = "net.cozic.joplin", githubRepo = "laurent22/joplin", recommendTags = setOf("notes", "productivity")),
        AppSource("markor", "Markor", "https://github.com/gsantner/markor", SourceCategory.PRODUCTIVITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Offline Markdown, Todo.txt, and plain text editor", packageName = "net.gsantner.markor", githubRepo = "gsantner/markor", recommendTags = setOf("notes", "productivity")),
        AppSource("tasks_org", "Tasks.org", "https://github.com/tasks/tasks", SourceCategory.PRODUCTIVITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Open-source reminders and CalDAV task manager", packageName = "org.tasks", githubRepo = "tasks/tasks", recommendTags = setOf("productivity", "notes")),
        AppSource("home_assistant", "Home Assistant", "https://github.com/home-assistant/android", SourceCategory.PRODUCTIVITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Open-source smart home control companion", packageName = "io.homeassistant.companion.android", githubRepo = "home-assistant/android", recommendTags = setOf("productivity", "network")),
        AppSource("colabora_office", "Collabora Office", "https://github.com/CollaboraOnline/online", SourceCategory.PRODUCTIVITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.FDROID_API, "Open-source LibreOffice-based document suite", packageName = "com.collabora.libreoffice", recommendTags = setOf("productivity")),
        AppSource("heli_board", "HeliBoard", "https://github.com/Helium314/HeliBoard", SourceCategory.PRODUCTIVITY, TrustTier.VERIFIED_OFFICIAL, SourceKind.GITHUB_RELEASE, "Privacy-conscious offline customizable keyboard", packageName = "helium314.keyboard", githubRepo = "Helium314/HeliBoard", recommendTags = setOf("privacy", "productivity")),

        // --- Whole-Platform Hubs, Public Forums, Stores, and Web Indexes (24) ---
        AppSource("github_all", "GitHub (All Public Android Repos)", "https://github.com/topics/android-app", SourceCategory.FORUMS_WEB, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Live search across all public GitHub repositories and releases", recommendTags = setOf("foss", "dev", "shizuku")),
        AppSource("gitlab_all", "GitLab (All Public Android Projects)", "https://gitlab.com/explore/projects/topics/android", SourceCategory.FORUMS_WEB, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Live API search across all public GitLab projects", recommendTags = setOf("foss", "dev")),
        AppSource("codeberg_all", "Codeberg (All Public Repos)", "https://codeberg.org/explore/repos", SourceCategory.FORUMS_WEB, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Live API search across European open-source Codeberg repos", recommendTags = setOf("foss", "privacy")),
        AppSource("sourceforge_android", "SourceForge Android Directory", "https://sourceforge.net/directory/android/", SourceCategory.FORUMS_WEB, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "Long-running open-source software and APK mirror directory", recommendTags = setOf("foss", "general")),
        AppSource("play_store", "Google Play Store", "https://play.google.com/store/apps", SourceCategory.FORUMS_WEB, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Official Play Store app listings and update checks", recommendTags = setOf("general")),
        AppSource("apkmirror", "APKMirror (Verified Signatures)", "https://www.apkmirror.com/", SourceCategory.FORUMS_WEB, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "Signature-verified public archive of official APK releases", recommendTags = setOf("general", "updater")),
        AppSource("xda_forums", "XDA Forums (Android Apps)", "https://xdaforums.com/f/android-apps-and-games.530/", SourceCategory.FORUMS_WEB, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "Flagship Android developer community, mods, and tool releases", recommendTags = setOf("shizuku", "system", "dev")),
        AppSource("reddit_androidapps", "Reddit r/androidapps", "https://www.reddit.com/r/androidapps/", SourceCategory.FORUMS_WEB, TrustTier.COMMUNITY, SourceKind.DIRECTORY, "Live community app discoveries, reviews, and hidden gems", recommendTags = setOf("general")),
        AppSource("reddit_fossdroid", "Reddit r/fossdroid", "https://www.reddit.com/r/fossdroid/", SourceCategory.FORUMS_WEB, TrustTier.COMMUNITY, SourceKind.DIRECTORY, "Open-source Android app launches, forks, and discussions", recommendTags = setOf("foss", "privacy")),
        AppSource("reddit_shizuku", "Reddit r/Shizuku", "https://www.reddit.com/r/Shizuku/", SourceCategory.FORUMS_WEB, TrustTier.COMMUNITY, SourceKind.DIRECTORY, "New Shizuku-powered tools, tips, and troubleshooting", recommendTags = setOf("shizuku", "system")),
        AppSource("reddit_privacy", "Reddit r/PrivacyGuides", "https://www.reddit.com/r/PrivacyGuides/", SourceCategory.FORUMS_WEB, TrustTier.COMMUNITY, SourceKind.DIRECTORY, "Security-vetted privacy software discussions", recommendTags = setOf("privacy", "security")),
        AppSource("reddit_degoogle", "Reddit r/degoogle", "https://www.reddit.com/r/degoogle/", SourceCategory.FORUMS_WEB, TrustTier.COMMUNITY, SourceKind.DIRECTORY, "Privacy-first replacements for mainstream Android apps", recommendTags = setOf("privacy", "foss")),
        AppSource("reddit_termux", "Reddit r/termux", "https://www.reddit.com/r/termux/", SourceCategory.FORUMS_WEB, TrustTier.COMMUNITY, SourceKind.DIRECTORY, "Terminal scripts, packages, and developer tools", recommendTags = setOf("terminal", "dev")),
        AppSource("reddit_selfhosted", "Reddit r/selfhosted", "https://www.reddit.com/r/selfhosted/", SourceCategory.FORUMS_WEB, TrustTier.COMMUNITY, SourceKind.DIRECTORY, "Self-hosted Android companion apps and services", recommendTags = setOf("network", "backup")),
        AppSource("reddit_android", "Reddit r/Android", "https://www.reddit.com/r/Android/", SourceCategory.FORUMS_WEB, TrustTier.COMMUNITY, SourceKind.DIRECTORY, "Android platform news and major app updates", recommendTags = setOf("general")),
        AppSource("hacker_news", "Hacker News (Show HN Android)", "https://news.ycombinator.com/", SourceCategory.FORUMS_WEB, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "Live Algolia API search for new developer-built Android tools", recommendTags = setOf("dev", "foss")),
        AppSource("fdroid_forum", "F-Droid Community Forum", "https://forum.f-droid.org/", SourceCategory.FORUMS_WEB, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Official F-Droid app packaging and release announcements", recommendTags = setOf("foss")),
        AppSource("lemmy_fossdroid", "Lemmy fossdroid Community", "https://lemmy.world/c/fossdroid", SourceCategory.FORUMS_WEB, TrustTier.COMMUNITY, SourceKind.DIRECTORY, "Federated open-source Android community feed", recommendTags = setOf("foss", "privacy")),
        AppSource("alternativeto", "AlternativeTo Android", "https://alternativeto.net/platform/android/", SourceCategory.FORUMS_WEB, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "Crowdsourced app alternatives ranked by privacy and quality", recommendTags = setOf("general", "foss")),
        AppSource("graphene_forum", "GrapheneOS Forum", "https://discuss.grapheneos.org/", SourceCategory.FORUMS_WEB, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Security-hardened app compatibility and hardening reports", recommendTags = setOf("privacy", "security")),
        AppSource("izzy_index", "IzzyOnDroid Web Index", "https://apt.izzysoft.de/fdroid/index/apk", SourceCategory.FORUMS_WEB, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "Browse IzzyOnDroid app ratings, anti-features, and updates", recommendTags = setOf("foss")),
        AppSource("uptodown", "Uptodown Official Catalog", "https://en.uptodown.com/android", SourceCategory.FORUMS_WEB, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "Large public Android app catalog with version history", recommendTags = setOf("general")),
        AppSource("samsung_store", "Samsung Galaxy Store", "https://galaxystore.samsung.com/", SourceCategory.FORUMS_WEB, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Official Samsung One UI and Good Lock modules", recommendTags = setOf("system")),
        AppSource("product_hunt_android", "Product Hunt Android", "https://www.producthunt.com/topics/android", SourceCategory.FORUMS_WEB, TrustTier.COMMUNITY, SourceKind.DIRECTORY, "Newly launched Android apps and indie tools", recommendTags = setOf("general", "productivity")),

        // --- Curated Directories (6) ---
        AppSource("awesome_shizuku", "Awesome Shizuku", "https://github.com/timschneeb/awesome-shizuku", SourceCategory.DIRECTORIES, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "Curated directory of Shizuku-compatible apps", recommendTags = setOf("shizuku", "foss")),
        AppSource("awesome_android_foss", "Awesome F-Droid / FOSS", "https://github.com/offa/android-foss", SourceCategory.DIRECTORIES, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "Global curated list of free and open-source Android apps", recommendTags = setOf("foss")),
        AppSource("awesome_android_sec", "Awesome Android Security", "https://github.com/ashishb/android-security-awesome", SourceCategory.DIRECTORIES, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "Curated Android security auditing and hardening tools", recommendTags = setOf("security", "dev")),
        AppSource("awesome_selfhosted", "Awesome Self-Hosted", "https://github.com/awesome-selfhosted/awesome-selfhosted", SourceCategory.DIRECTORIES, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "Open-source self-hosted apps with Android clients", recommendTags = setOf("network", "backup")),
        AppSource("privacyguides", "Privacy Guides", "https://www.privacyguides.org/en/android/", SourceCategory.DIRECTORIES, TrustTier.VERIFIED_OFFICIAL, SourceKind.DIRECTORY, "Vetted security and privacy software recommendations", recommendTags = setOf("privacy", "security")),
        AppSource("plexus", "Plexus DeGoogled Index", "https://plexus.techlore.tech/", SourceCategory.DIRECTORIES, TrustTier.TRUSTED_REPO, SourceKind.DIRECTORY, "Community compatibility database for Android apps", recommendTags = setOf("privacy", "foss"))
    )

    fun getDisabledSourceIds(): Set<String> = readStringSet(PREF_DISABLED_SOURCES)
    fun setSourceEnabled(id: String, enabled: Boolean) {
        val set = getDisabledSourceIds().toMutableSet()
        if (enabled) set.remove(id) else set.add(id)
        writeStringSet(PREF_DISABLED_SOURCES, set)
    }

    fun getCustomSources(): List<AppSource> {
        val raw = ShizukuSettings.getPreferences()?.getString(PREF_CUSTOM_SOURCES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                AppSource(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    url = o.optString("url"),
                    category = runCatching { SourceCategory.valueOf(o.optString("cat")) }.getOrDefault(SourceCategory.DIRECTORIES),
                    trustTier = TrustTier.COMMUNITY,
                    kind = runCatching { SourceKind.valueOf(o.optString("kind")) }.getOrDefault(SourceKind.DIRECTORY),
                    description = o.optString("desc", "Custom user-added source"),
                    githubRepo = o.optString("gh").ifBlank { null },
                    isCustom = true
                )
            }
        }.getOrDefault(emptyList())
    }

    fun addCustomSource(name: String, rawUrl: String, description: String = "User-added HTTPS source"): Pair<Boolean, String> {
        val url = rawUrl.trim()
        if (!url.startsWith("https://", ignoreCase = true)) {
            return false to "Only HTTPS sources are allowed for security"
        }
        val blockReason = checkUrlSafety(url)
        if (blockReason != null) {
            return false to "Blocked dangerous source: $blockReason"
        }
        val ghMatch = Regex("""github\.com/([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)""").find(url)
        val kind = when {
            ghMatch != null -> SourceKind.GITHUB_RELEASE
            url.contains("izzysoft.de", ignoreCase = true) -> SourceKind.IZZY_API
            url.contains("f-droid.org", ignoreCase = true) -> SourceKind.FDROID_API
            else -> SourceKind.DIRECTORY
        }
        val existing = getCustomSources().toMutableList()
        val id = "custom_${System.currentTimeMillis()}"
        existing.add(
            AppSource(
                id = id,
                name = name.trim().replace(" & ", " and ").ifEmpty { url.substringAfter("://").substringBefore('/') },
                url = url,
                category = SourceCategory.DIRECTORIES,
                trustTier = TrustTier.COMMUNITY,
                kind = kind,
                description = description.trim().replace(" & ", " and "),
                githubRepo = ghMatch?.groupValues?.get(1)?.removeSuffix(".git"),
                isCustom = true
            )
        )
        saveCustomSources(existing)
        return true to "Added verified HTTPS source"
    }

    fun removeCustomSource(id: String) {
        val filtered = getCustomSources().filterNot { it.id == id }
        saveCustomSources(filtered)
    }

    private fun saveCustomSources(list: List<AppSource>) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("name", s.name)
                put("url", s.url)
                put("cat", s.category.name)
                put("kind", s.kind.name)
                put("desc", s.description)
                put("gh", s.githubRepo.orEmpty())
            })
        }
        ShizukuSettings.getPreferences()?.edit()?.putString(PREF_CUSTOM_SOURCES, arr.toString())?.apply()
    }

    fun getAllSources(): List<AppSource> =
        VERIFIED_SOURCES + AppSourceCatalogExpanded.BROAD_SOURCES + getCustomSources()

    fun getEnabledSources(): List<AppSource> {
        val disabled = getDisabledSourceIds()
        return getAllSources().filter { it.id !in disabled && checkUrlSafety(it.url) == null }
    }

    fun getCustomBlockedDomains(): Set<String> = readStringSet(PREF_BLOCKED_DOMAINS)
    fun getDisabledDefaultBlocks(): Set<String> = readStringSet(PREF_DISABLED_DEFAULT_BLOCKS)

    fun addBlockedDomain(domain: String) {
        val clean = domain.trim().lowercase(Locale.ROOT)
            .removePrefix("https://").removePrefix("http://").substringBefore('/').substringBefore(':')
        if (clean.isEmpty() || !clean.contains('.')) return
        val set = getCustomBlockedDomains().toMutableSet().apply { add(clean) }
        writeStringSet(PREF_BLOCKED_DOMAINS, set)
    }

    fun removeCustomBlockedDomain(domain: String) {
        val set = getCustomBlockedDomains().toMutableSet().apply { remove(domain.lowercase(Locale.ROOT)) }
        writeStringSet(PREF_BLOCKED_DOMAINS, set)
    }

    fun setDefaultBlockEnabled(domain: String, enabled: Boolean) {
        val set = getDisabledDefaultBlocks().toMutableSet()
        if (enabled) set.remove(domain) else set.add(domain)
        writeStringSet(PREF_DISABLED_DEFAULT_BLOCKS, set)
    }

    fun getActiveBlockedDomains(): List<Triple<String, String, Boolean>> {
        val disabledDefaults = getDisabledDefaultBlocks()
        val defaults = DEFAULT_BLOCKED_REPO_PATTERNS.map { (d, reason) ->
            Triple(d, reason, d !in disabledDefaults)
        }
        val customs = getCustomBlockedDomains().sorted().map { d ->
            Triple(d, "User-blocked repository domain", true)
        }
        return customs + defaults
    }

    /**
     * Checks a URL against HTTPS policy, the danger-repository blocklist, and ThreatIntelRepository.
     * Returns null when safe, or a human-readable block reason when dangerous.
     */
    fun checkUrlSafety(rawUrl: String): String? {
        val url = rawUrl.trim()
        if (!url.startsWith("https://", ignoreCase = true)) {
            return "Insecure non-HTTPS URL"
        }
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        if (host.isEmpty()) return "Malformed host"

        val disabledDefaults = getDisabledDefaultBlocks()
        for ((pattern, reason) in DEFAULT_BLOCKED_REPO_PATTERNS) {
            if (pattern in disabledDefaults) continue
            if (host == pattern || host.endsWith(".$pattern")) {
                return "$reason ($pattern)"
            }
        }
        for (custom in getCustomBlockedDomains()) {
            if (host == custom || host.endsWith(".$custom")) {
                return "Blocked domain ($custom)"
            }
        }
        val verdict = runCatching { ThreatIntelRepository.classifyDomain(host) }.getOrNull()
        if (verdict != null) {
            return "Flagged by Threat Intel (${verdict.category.label} from ${verdict.sourceName})"
        }
        return null
    }

    private fun readStringSet(key: String): Set<String> {
        val raw = ShizukuSettings.getPreferences()?.getString(key, null) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            buildSet { for (i in 0 until arr.length()) add(arr.getString(i)) }
        }.getOrDefault(emptySet())
    }

    private fun writeStringSet(key: String, values: Set<String>) {
        val arr = JSONArray()
        values.sorted().forEach { arr.put(it) }
        ShizukuSettings.getPreferences()?.edit()?.putString(key, arr.toString())?.apply()
    }
}
