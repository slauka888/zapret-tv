package com.zapret.tv

import android.app.Activity
import android.app.Dialog
import android.content.ComponentName
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import com.zapret.tv.core.AppController
import com.zapret.tv.core.isSuccessfulHttpProbe
import com.zapret.tv.core.isYoutubeCdnDiagnosticTarget
import com.zapret.tv.core.TrafficStore
import com.zapret.tv.data.ServiceRepository
import com.zapret.tv.data.StrategyRepository
import com.zapret.tv.data.ServiceProbeSummary
import com.zapret.tv.data.StrategyResult
import com.zapret.tv.data.Prefs
import com.zapret.tv.data.UpdateManager
import com.zapret.tv.services.ZapretVpnService
import com.zapret.tv.ui.ChoiceItem
import com.zapret.tv.ui.ScreenId
import com.zapret.tv.ui.dismissActiveDialog
import com.zapret.tv.ui.isDialogActive
import com.zapret.tv.ui.showChoiceDialog
import com.zapret.tv.ui.showConfirmDialog
import com.zapret.tv.ui.showCustomServiceDialog
import com.zapret.tv.ui.showInputDialog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppSmokeTest {

    @Before
    fun resetState() {
        RuntimeEnvironment.getApplication()
        AppController.onVpnStopped(null)
        idle(50)
        AppController.prefs.autoUpdate = false
        AppController.prefs.autoTest = false
    }

    private fun clickText(root: View, text: String) {
        val t = findText(root, text) ?: error("TextView '$text' not found; texts=${allTexts(root)}")
        val c = findClickableAncestor(t) ?: error("No clickable ancestor for '$text'")
        c.performClick()
    }

    private fun contentContainer(activity: MainActivity): FrameLayout =
        activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as FrameLayout

    private fun idle(ms: Long = 350) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    private fun allViews(root: View, out: MutableList<View> = ArrayList()): List<View> {
        out.add(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) allViews(root.getChildAt(i), out)
        }
        return out
    }

    private fun allTexts(root: View): List<String> =
        allViews(root).filterIsInstance<TextView>().map { it.text?.toString() ?: "" }

    private fun findText(root: View, text: String): TextView? =
        allViews(root).filterIsInstance<TextView>().firstOrNull { it.text?.toString() == text }

    private fun findClickableAncestor(v: View): View? {
        var cur: View? = v
        while (cur != null) {
            if (cur.isClickable && cur.isFocusable) return cur
            cur = cur.parent as? View
        }
        return null
    }

    @Test
    fun vpnServiceUsesTheControllerProcess() {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getServiceInfo(
            ComponentName(app, ZapretVpnService::class.java),
            0
        )
        assertEquals("VPN controller state must be shared with MainActivity", app.packageName, info.processName)
    }

    @Test
    fun httpProbeAcceptanceRejectsHttpErrorsAndEmptyBodySuccesses() {
        assertTrue(isSuccessfulHttpProbe(200, 128L, 128L))
        assertTrue(isSuccessfulHttpProbe(204, 0L, 0L))
        assertTrue(isSuccessfulHttpProbe(205, 0L, 0L))
        assertTrue(isSuccessfulHttpProbe(200, -1L, 1L))
        assertTrue(isSuccessfulHttpProbe(200, 300_000L, 256 * 1024L))

        assertFalse(isSuccessfulHttpProbe(200, 128L, 127L))
        assertFalse(isSuccessfulHttpProbe(200, 0L, 0L))
        assertFalse(isSuccessfulHttpProbe(200, -1L, 0L))
        assertFalse(isSuccessfulHttpProbe(301, 128L, 128L))
        assertFalse(isSuccessfulHttpProbe(403, 128L, 128L))
        assertFalse(isSuccessfulHttpProbe(404, 128L, 128L))
        assertFalse(isSuccessfulHttpProbe(500, 128L, 128L))
    }

    @Test
    fun groupedStrategyTargetsRetainServiceAttribution() {
        val groups = AppController.services.testTargetGroups()
        val flat = AppController.services.testTargets()
        assertTrue("YouTube remains highest priority", groups.first().serviceId == "youtube")
        assertTrue(groups.all { it.targets.isNotEmpty() })
        assertEquals(groups.flatMap { it.targets }, flat)
        assertEquals(12, flat.size)
        assertEquals(flat.size, flat.distinct().size)
        assertEquals(groups.size, groups.map { it.serviceId }.distinct().size)
        val youtubeTargets = groups.first { it.serviceId == "youtube" }.targets
        assertTrue(
            "YouTube needs a stable HTTPS 204 probe, not only hostname-root requests",
            youtubeTargets.contains("https://www.youtube.com/generate_204")
        )
        assertEquals(
            "Two actual googlevideo edge hosts should be sampled for transport diagnostics",
            2,
            youtubeTargets.count { isYoutubeCdnDiagnosticTarget(it) }
        )
        assertTrue("Google keeps at least one test target when enabled", groups.any { it.serviceId == "google" })
    }


    @Test
    fun youtubeOnlyAutotestUsesOnlyYoutubeAndIncludesVideoCdnDiagnostics() {
        val services = AppController.services
        val previous = services.all().associate { it.id to services.isEnabled(it.id) }
        try {
            previous.keys.forEach { id -> services.setEnabled(id, id == "youtube") }

            val groups = services.testTargetGroups()
            assertEquals(listOf("youtube"), groups.map { it.serviceId })
            val targets = groups.single().targets
            assertEquals(12, targets.size)
            assertTrue(targets.contains("https://www.youtube.com/generate_204"))
            assertEquals(2, targets.count { isYoutubeCdnDiagnosticTarget(it) })
        } finally {
            previous.forEach { (id, enabled) -> services.setEnabled(id, enabled) }
        }
    }

    @Test
    fun strategyResultsPersistPerServiceBreakdown() {
        val result = StrategyResult(
            strategyId = "test",
            passed = 4,
            total = 6,
            avgMs = 800,
            score = 699200L,
            updatedAt = 123456L,
            serviceResults = mapOf(
                "youtube" to ServiceProbeSummary("YouTube", 3, 4, 700, 749300L),
                "discord" to ServiceProbeSummary("Discord", 1, 2, 900, 499100L)
            ),
            diagnosticProbeCount = 4,
            diagnosticHttpResponses = 3,
            diagnosticHttpStatusCounts = mapOf(200 to 2, 404 to 1)
        )
        val restored = StrategyResult.fromJson(result.toJson())
        assertEquals(result.serviceResults, restored.serviceResults)
        assertEquals(result.diagnosticProbeCount, restored.diagnosticProbeCount)
        assertEquals(result.diagnosticHttpResponses, restored.diagnosticHttpResponses)
        assertEquals(result.diagnosticHttpStatusCounts, restored.diagnosticHttpStatusCounts)
        assertEquals(result.passed, restored.passed)
        assertEquals(result.total, restored.total)
    }

    @Test
    fun dashboardRendersAndNavigatesAllScreens() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val activity = controller.get()
        val container = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as FrameLayout

        val dash = container.getChildAt(0)
        assertNotNull(dash)
        val dashTexts = allTexts(dash)
        assertTrue("ZAPRET title expected: $dashTexts", dashTexts.contains("ZAPRET"))
        assertTrue(dashTexts.any { it == "ВЫКЛЮЧЕН" })
        assertTrue(dashTexts.any { it.contains("YouTube") })
        assertTrue("Strategies is the single entry point for manual selection and autotest", dashTexts.contains("Стратегии"))
        assertFalse("A separate duplicate Autotest tile must not be shown", dashTexts.contains("Автотест"))

        val screens = listOf(
            ScreenId.SERVICES to "YouTube",
            ScreenId.STRATEGIES to "АВТОТЕСТ СТРАТЕГИЙ",
            ScreenId.TRAFFIC to "Анализ трафика",
            ScreenId.UPDATES to "САМООБНОВЛЕНИЕ APK",
            ScreenId.SETTINGS to "СЕТЬ И VPN"
        )
        for ((id, expected) in screens) {
            activity.navigate(id)
            idle()
            val root = container.getChildAt(0)
            val texts = allTexts(root)
            assertTrue("screen $id should contain '$expected'; got $texts", texts.any { it == expected })
            idle(120)
        }

        repeat(5) { activity.goBack(); idle() }
        val backTexts = allTexts(container.getChildAt(0))
        assertTrue("back on dashboard: $backTexts", backTexts.contains("ZAPRET"))
    }

    @Test
    fun servicesToggleAndStrategiesSelectionWork() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val activity = controller.get()
        val container = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as FrameLayout

        activity.navigate(ScreenId.SERVICES)
        idle()
        val servicesRoot = container.getChildAt(0)
        assertTrue(AppController.services.isEnabled("youtube"))
        val ytTitle = findText(servicesRoot, "YouTube")
        assertNotNull("YouTube row expected", ytTitle)
        val ytRow = findClickableAncestor(ytTitle!!)
        assertNotNull(ytRow)
        ytRow!!.performClick()
        idle(120)
        assertFalse("youtube disabled after click", AppController.services.isEnabled("youtube"))
        // Text should update in place without rebuilding the list.
        assertTrue("row should show ВЫКЛ: ${allTexts(ytRow)}", allTexts(ytRow).any { it == "ВЫКЛ" })
        findClickableAncestor(findText(servicesRoot, "YouTube")!!)!!.performClick()
        idle(120)
        assertTrue(AppController.services.isEnabled("youtube"))

        // Discord row toggles too
        val discord = findText(servicesRoot, "Discord")
        assertNotNull(discord)
        findClickableAncestor(discord!!)!!.performClick()
        idle(120)
        assertFalse(AppController.services.isEnabled("discord"))
        findClickableAncestor(findText(servicesRoot, "Discord")!!)!!.performClick()
        idle(120)
        assertTrue(AppController.services.isEnabled("discord"))

        // Strategies: pick another strategy row
        activity.navigate(ScreenId.STRATEGIES)
        idle()
        val stratRoot = container.getChildAt(0)
        val list = AppController.strategies.strategies
        assertTrue("expected bundled strategies", list.size >= 10)
        val target = list.first { it.id != AppController.strategies.selected().id }
        val rowTitle = findText(stratRoot, "01. ${list[0].name}")
        assertNotNull("first strategy row expected", rowTitle)
        val row = findClickableAncestor(rowTitle!!)!!
        row.performClick()
        idle()
        val expected = list[0].id
        assertEquals(expected, AppController.strategies.selected().id)
        assertTrue(allTexts(stratRoot).any { it == "ВЫБРАНА" })
        // restore
        AppController.selectStrategy(target.id)
        idle()
    }

    @Test
    fun trafficScreenRendersLiveEvents() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val activity = controller.get()
        val container = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as FrameLayout
        activity.navigate(ScreenId.TRAFFIC)
        idle()
        val root = container.getChildAt(0)
        val texts = allTexts(root)
        assertTrue(texts.any { it.contains("VPN выключен") })
        assertTrue("Traffic screen links to the one strategy/autotest screen", texts.contains("Стратегии"))
        assertFalse("Traffic screen must not provide a second direct autotest action", texts.contains("Автотест"))

        AppController.traffic.reset()
        AppController.onTelemetryEvent(JSONObject("{\"t\":\"n\",\"id\":7,\"ip\":\"142.250.1.1\",\"port\":443,\"proto\":\"tcp\",\"ts\":${System.currentTimeMillis()}}"))
        AppController.onTelemetryEvent(JSONObject("{\"t\":\"h\",\"id\":7,\"host\":\"rr1---sn.googlevideo.com\"}"))
        AppController.onTelemetryEvent(JSONObject("{\"t\":\"s\",\"id\":7,\"st\":\"open\"}"))
        AppController.onTelemetryEvent(JSONObject("{\"t\":\"x\",\"id\":7,\"up\":1200,\"down\":80000,\"dur\":850,\"st\":\"ok\"}"))
        AppController.onTelemetryEvent(JSONObject("{\"t\":\"n\",\"id\":8,\"ip\":\"104.16.1.1\",\"port\":443,\"proto\":\"tcp\",\"ts\":${System.currentTimeMillis()}}"))
        AppController.onTelemetryEvent(JSONObject("{\"t\":\"h\",\"id\":8,\"host\":\"discord.com\"}"))
        AppController.onTelemetryEvent(JSONObject("{\"t\":\"d\",\"id\":8,\"r\":8}"))
        AppController.onTelemetryEvent(JSONObject("{\"t\":\"x\",\"id\":8,\"up\":500,\"down\":0,\"dur\":2200,\"st\":\"failed\"}"))
        idle(500)

        val after = allTexts(root)
        assertTrue("active/ok/bypass stats expected: $after", after.contains("rr1---sn.googlevideo.com"))
        assertTrue(after.contains("discord.com"))
        assertTrue(after.contains("ОТКРЫТО"))
        assertTrue(after.contains("БЛОКИРОВКА DPI"))
        val st = AppController.traffic.stats()
        assertEquals(2, st.totalStarted)
        assertEquals(1, st.ok)
        assertEquals(1, st.blocked)

        // Clicking a connection row opens details dialog with the host name.
        val rowTitle = findText(root, "discord.com")
        assertNotNull(rowTitle)
        val row = findClickableAncestor(rowTitle!!)!!
        row.performClick()
        idle()
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        assertTrue(dialog.isShowing)
        val dialogTexts = allTexts(dialog.window!!.decorView)
        assertTrue(dialogTexts.any { it.contains("БЛОКИРОВКА DPI") })
        assertTrue(dialogTexts.any { it.contains("Открыть стратегии") || it.contains("Понятно") })
        dismissActiveDialog()
        idle()
        assertFalse(isDialogActive())
    }

    @Test
    fun dialogsWorkEndToEnd() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val activity = controller.get()

        var inputResult: String? = null
        showInputDialog(
            activity, "Заголовок", "Сообщение", initial = "1.1.1.1", hint = "1.1.1.1",
            validate = { v -> if (v.isEmpty()) "пусто" else null }
        ) { inputResult = it }
        idle(250)
        assertTrue(isDialogActive())
        var dialog: Dialog = ShadowDialog.getLatestDialog()
        var decor = dialog.window!!.decorView
        assertTrue(allTexts(decor).contains("Заголовок"))
        findText(decor, "Сохранить")!!.performClick()
        idle(200)
        assertEquals("1.1.1.1", inputResult)
        assertFalse(isDialogActive())

        var confirmed = false
        showConfirmDialog(activity, "Удалить?", "Точно", confirmLabel = "Удалить", danger = true) {
            confirmed = true
        }
        idle(250)
        dialog = ShadowDialog.getLatestDialog()
        decor = dialog.window!!.decorView
        findText(decor, "Удалить")!!.performClick()
        idle(200)
        assertTrue(confirmed)
        assertFalse(isDialogActive())

        var picked: String? = null
        showChoiceDialog(
            activity, "Таймаут", "Выберите",
            listOf(ChoiceItem("1500", "1500 мс"), ChoiceItem("3500", "3500 мс", "Надёжнее")),
            "1500"
        ) { picked = it }
        idle(250)
        dialog = ShadowDialog.getLatestDialog()
        decor = dialog.window!!.decorView
        findClickableAncestor(findText(decor, "3500 мс")!!)!!.performClick()
        idle(200)
        assertEquals("3500", picked)
        assertFalse(isDialogActive())

        var savedName: String? = null
        var savedDomains: List<String>? = null
        showCustomServiceDialog(activity, null) { name, domains ->
            savedName = name
            savedDomains = domains
        }
        idle(400)
        assertTrue(isDialogActive())
        dialog = ShadowDialog.getLatestDialog()
        decor = dialog.window!!.decorView
        val edits = allViews(decor).filterIsInstance<EditText>()
        assertEquals(2, edits.size)
        edits[0].setText("Мой сервис")
        edits[1].setText("example.org, 10.0.0.1\nsub.example.org")
        findText(decor, "Сохранить")!!.performClick()
        idle(200)
        assertEquals("Мой сервис", savedName)
        assertEquals(listOf("example.org", "10.0.0.1", "sub.example.org"), savedDomains)
        assertFalse(isDialogActive())

        // Validation keeps the dialog open on empty name.
        var notCalled = true
        showCustomServiceDialog(activity, null) { _, _ -> notCalled = false }
        idle(400)
        dialog = ShadowDialog.getLatestDialog()
        decor = dialog.window!!.decorView
        findText(decor, "Сохранить")!!.performClick()
        idle(200)
        assertTrue(notCalled)
        assertTrue(isDialogActive())
        assertTrue(allTexts(decor).any { it.contains("Введите название") })
        dismissActiveDialog()
        idle()
        assertFalse(isDialogActive())
    }

    @Test
    fun updateScreenShowsVersionAndSettingsReflectToggles() {
        RuntimeEnvironment.getApplication().getSharedPreferences("zapret_tv", 0).edit()
            .remove("apk_manifest_url").commit()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val activity = controller.get()
        val container = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as FrameLayout

        activity.navigate(ScreenId.UPDATES)
        idle()
        var texts = allTexts(container.getChildAt(0))
        assertTrue(texts.any { it.contains(BuildConfig.VERSION_NAME) })
        val expectedChannelLabel = if (BuildConfig.DEBUG) {
            "GitHub Developer • по умолчанию"
        } else {
            "GitHub Releases • по умолчанию"
        }
        assertTrue(texts.any { it == expectedChannelLabel })

        activity.navigate(ScreenId.SETTINGS)
        idle()
        val settingsRoot = container.getChildAt(0)
        texts = allTexts(settingsRoot)
        assertTrue(texts.contains("1.1.1.1"))
        assertTrue(texts.contains("2200 мс"))

        val autoStart = findText(settingsRoot, "Автозапуск при включении ТВ")
        assertNotNull(autoStart)
        val row = findClickableAncestor(autoStart!!)!!
        val before = AppController.prefs.autoStart
        row.performClick()
        idle(120)
        assertEquals(!before, AppController.prefs.autoStart)
        row.performClick()
        idle(120)
        assertEquals(before, AppController.prefs.autoStart)
    }

    @Test
    fun trafficStoreClassifiesStates() {
        val store = TrafficStore()
        fun ev(json: String) = store.onEvent(JSONObject(json))

        ev("{\"t\":\"n\",\"id\":1,\"ip\":\"1.2.3.4\",\"port\":443,\"proto\":\"tcp\",\"ts\":1000}")
        ev("{\"t\":\"h\",\"id\":1,\"host\":\"youtube.com\"}")
        ev("{\"t\":\"x\",\"id\":1,\"up\":10,\"down\":20,\"dur\":5,\"st\":\"ok\"}")

        ev("{\"t\":\"n\",\"id\":2,\"ip\":\"1.2.3.5\",\"port\":443,\"proto\":\"tcp\",\"ts\":1001}")
        ev("{\"t\":\"d\",\"id\":2,\"r\":1}")
        ev("{\"t\":\"x\",\"id\":2,\"up\":10,\"down\":20,\"dur\":5,\"st\":\"ok\"}")

        ev("{\"t\":\"n\",\"id\":3,\"ip\":\"1.2.3.6\",\"port\":443,\"proto\":\"tcp\",\"ts\":1002}")
        ev("{\"t\":\"d\",\"id\":3,\"r\":8}")
        ev("{\"t\":\"x\",\"id\":3,\"up\":10,\"down\":0,\"dur\":2200,\"st\":\"failed\"}")

        ev("{\"t\":\"n\",\"id\":4,\"ip\":\"1.2.3.7\",\"port\":443,\"proto\":\"tcp\",\"ts\":1003}")
        ev("{\"t\":\"x\",\"id\":4,\"up\":10,\"down\":0,\"dur\":900,\"st\":\"failed\"}")

        ev("{\"t\":\"n\",\"id\":5,\"ip\":\"1.2.3.8\",\"port\":443,\"proto\":\"tcp\",\"ts\":1004}")
        ev("{\"t\":\"x\",\"id\":5,\"up\":1,\"down\":0,\"dur\":10,\"st\":\"aborted\"}")

        ev("{\"t\":\"n\",\"id\":6,\"ip\":\"1.2.3.9\",\"port\":443,\"proto\":\"tcp\",\"ts\":1005}")
        ev("{\"t\":\"s\",\"id\":6,\"st\":\"open\"}")

        val st = store.stats()
        assertEquals(6, st.totalStarted)
        assertEquals(1, st.active)
        assertEquals(1, st.ok)
        assertEquals(1, st.bypass)
        assertEquals(1, st.blocked)
        assertEquals(2, st.failed)

        val snap = store.snapshot(10)
        assertEquals(listOf(6L, 5L, 4L, 3L, 2L, 1L), snap.map { it.id })
        assertEquals("ok", snap.first { it.id == 1L }.finalState)
        assertEquals("bypass", snap.first { it.id == 2L }.finalState)
        assertEquals("blocked", snap.first { it.id == 3L }.finalState)
        assertEquals("failed", snap.first { it.id == 4L }.finalState)
        assertEquals("aborted", snap.first { it.id == 5L }.finalState)
        assertEquals("ОТКРЫТО", snap.first { it.id == 6L }.stateLabel())
        assertEquals("БЛОКИРОВКА DPI", snap.first { it.id == 3L }.stateLabel())
        assertTrue(snap.first { it.id == 3L }.isProblem())
        assertEquals("таймаут (похоже на DPI)", com.zapret.tv.data.detectReason(8))

        store.finishActive()
        val st2 = store.stats()
        assertEquals(0, st2.active)
        assertEquals(3, st2.failed)
        assertEquals("aborted", store.snapshot(1).first().finalState)
        store.reset()
        assertEquals(0, store.stats().totalStarted)
        assertTrue(store.snapshot(10).isEmpty())
    }

    @Test
    fun repositoriesAndParsersWork() {
        // shellSplit
        assertEquals(
            listOf("-n", "{sni}", "-Qr", "-f-1", "a b"),
            StrategyRepository.shellSplit("-n {sni} -Qr -f-1 \"a b\"")
        )
        // sanitizeDomains
        assertEquals(
            listOf("rutracker.org", "1.2.3.4", "sub.example.com"),
            ServiceRepository.sanitizeDomains("https://rutracker.org/forum, 1.2.3.4\n*.sub.example.com.")
        )
        assertTrue(ServiceRepository.looksLikeIp("1.2.3.4"))
        assertFalse(ServiceRepository.looksLikeIp("youtube.com"))

        // version comparison
        assertTrue(UpdateManager.isNewerVersion("1.10.0", "1.9.9"))
        assertFalse(UpdateManager.isNewerVersion("1.0.0", "1.0.0"))
        assertFalse(UpdateManager.isNewerVersion("0.9.9", "1.0.0"))
        assertTrue(UpdateManager.isNewerVersion("2", "1.9.9"))

        // Default service targets
        val targets = AppController.services.testTargets()
        assertTrue(targets.size in 3..12)
        assertEquals("https://www.youtube.com/generate_204", targets.first())
        assertTrue(targets.contains("youtu.be"))

        // Strategies bundled
        val list = AppController.strategies.strategies
        assertTrue(list.size >= 60)
        val args = AppController.strategies.resolveArgs(list[0], 10900)
        assertEquals(listOf("--ip", "127.0.0.1", "--port", "10900"), args.take(4))
        assertTrue(args.size > 4)
        assertEquals(
            StrategyRepository.shellSplit(list[0].args.replace("{sni}", AppController.strategies.sni)),
            args.drop(4)
        )
        assertTrue(args.none { it.contains("{sni}") })

        // Traffic tags
        assertEquals("YouTube", AppController.services.tagFor("rr1---sn.googlevideo.com", ""))
        assertEquals("Discord", AppController.services.tagFor("discord.com", ""))
        assertEquals("Другое", AppController.services.tagFor("example.net", ""))
    }

    @Test
    fun customServiceCanBeAddedEditedAndDeleted() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val activity = controller.get()
        val container = contentContainer(activity)
        activity.navigate(ScreenId.SERVICES)
        idle()
        val root = container.getChildAt(0)
        val listBefore = AppController.services.testTargets()

        // Add
        clickText(root, "+  Добавить свой сервис")
        idle(450)
        var dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        assertTrue(isDialogActive())
        var decor = dialog.window!!.decorView
        var edits = allViews(decor).filterIsInstance<EditText>()
        assertEquals(2, edits.size)
        edits[0].setText("Мой сервис")
        edits[1].setText("example.org, 10.0.0.1")
        clickText(decor, "Сохранить")
        idle(600)
        assertFalse(isDialogActive())

        val created = AppController.services.customServices().firstOrNull { it.name == "Мой сервис" }
        assertNotNull("custom service should be saved", created)
        assertTrue("new custom service enabled", AppController.services.isEnabled(created!!.id))
        assertEquals(listOf("example.org", "10.0.0.1"), created.domains)
        assertEquals("Мой сервис", AppController.services.tagFor("sub.example.org", ""))
        assertEquals("Мой сервис", AppController.services.tagFor("", "10.0.0.1"))
        // Every enabled service reserves a probe, including the newly added custom service.
        assertTrue(AppController.services.testTargets().contains("example.org"))
        AppController.services.setEnabled("discord", false)
        AppController.services.setEnabled("telegram", false)
        val customTargets = AppController.services.testTargets()
        assertTrue("custom domain in test targets: $customTargets", customTargets.contains("example.org"))
        assertTrue("custom IP in test targets: $customTargets", customTargets.contains("10.0.0.1"))
        AppController.services.setEnabled("discord", true)
        AppController.services.setEnabled("telegram", true)

        var texts = allTexts(root)
        assertTrue("added service visible: $texts", texts.contains("Мой сервис"))
        assertTrue("СВОЙ badge visible", texts.contains("СВОЙ"))
        assertTrue("domain counter: $texts", texts.any { it.startsWith("2 домен.") })
        assertTrue("enabled state visible", texts.count { it == "ВКЛ" } >= 1)

        // Edit
        clickText(root, "Изменить")
        idle(450)
        dialog = ShadowDialog.getLatestDialog()
        decor = dialog.window!!.decorView
        edits = allViews(decor).filterIsInstance<EditText>()
        assertEquals("Мой сервис", edits[0].text.toString())
        assertTrue(edits[1].text.toString().contains("example.org"))
        edits[0].setText("Мой сервис 2")
        edits[1].setText("example.net")
        clickText(decor, "Сохранить")
        idle(600)
        assertFalse(isDialogActive())
        assertTrue(AppController.services.customServices().any { it.name == "Мой сервис 2" })
        assertEquals(listOf("example.net"), AppController.services.customServices().first().domains)
        texts = allTexts(root)
        assertTrue(texts.contains("Мой сервис 2"))
        assertFalse(texts.contains("Мой сервис"))
        assertEquals("Другое", AppController.services.tagFor("example.org", ""))

        // Delete (with confirmation)
        clickText(root, "Удалить")
        idle(450)
        dialog = ShadowDialog.getLatestDialog()
        decor = dialog.window!!.decorView
        assertTrue(allTexts(decor).any { it.contains("Удалить сервис?") })
        clickText(decor, "Удалить")
        idle(600)
        assertFalse(isDialogActive())
        assertTrue(AppController.services.customServices().isEmpty())
        texts = allTexts(root)
        assertFalse("deleted service gone: $texts", texts.contains("Мой сервис 2"))
        assertTrue(texts.any { it.contains("Пока пусто") })
        // Builtin targets unaffected by the removed test target.
        assertTrue(AppController.services.testTargets().containsAll(listBefore))
    }

    @Test
    fun settingsDialogsUpdatePrefsAndResetResults() {
        AppController.strategies.recordResult(
            StrategyResult("flowseal", 3, 3, 900, 299100L, 123456L)
        )
        AppController.prefs.lastTestAt = 123456L
        AppController.prefs.lastTestSummary = "Лучшая: тест"
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val activity = controller.get()
        val container = contentContainer(activity)
        activity.navigate(ScreenId.SETTINGS)
        idle()
        val root = container.getChildAt(0)

        // DNS: invalid input keeps the dialog open, valid value is saved.
        clickText(root, "DNS-сервер")
        idle(400)
        var dialog = ShadowDialog.getLatestDialog()
        var decor = dialog.window!!.decorView
        var edit = allViews(decor).filterIsInstance<EditText>().first()
        assertEquals("1.1.1.1", edit.text.toString())
        edit.setText("плохой адрес!")
        clickText(decor, "Сохранить")
        idle(250)
        assertTrue("dialog stays open on invalid DNS", isDialogActive())
        assertTrue(allTexts(decor).any { it.contains("Некорректный адрес DNS") })
        edit.setText("8.8.8.8")
        clickText(decor, "Сохранить")
        idle(400)
        assertFalse(isDialogActive())
        assertEquals("8.8.8.8", AppController.prefs.dns)
        assertTrue(allTexts(root).contains("8.8.8.8"))

        // Cancelling an edit does not change the value.
        clickText(root, "DNS-сервер")
        idle(400)
        dialog = ShadowDialog.getLatestDialog()
        decor = dialog.window!!.decorView
        allViews(decor).filterIsInstance<EditText>().first().setText("9.9.9.9")
        clickText(decor, "Отмена")
        idle(300)
        assertFalse(isDialogActive())
        assertEquals("8.8.8.8", AppController.prefs.dns)

        // Test timeout choice.
        clickText(root, "Таймаут проверки в автотесте")
        idle(400)
        dialog = ShadowDialog.getLatestDialog()
        decor = dialog.window!!.decorView
        clickText(decor, "3500 мс")
        idle(400)
        assertEquals(3500, AppController.prefs.testTimeoutMs)
        assertTrue(allTexts(root).contains("3500 мс"))

        // IPv6 toggle applies to prefs (VPN is stopped so no restart).
        val ipv6Before = AppController.prefs.ipv6
        clickText(root, "IPv6 в туннеле")
        idle(300)
        assertEquals(!ipv6Before, AppController.prefs.ipv6)
        clickText(root, "IPv6 в туннеле")
        idle(300)
        assertEquals(ipv6Before, AppController.prefs.ipv6)

        // Reset auto-test results.
        clickText(root, "Результаты автотеста")
        idle(400)
        dialog = ShadowDialog.getLatestDialog()
        decor = dialog.window!!.decorView
        assertTrue(allTexts(decor).any { it.contains("Сбросить результаты автотеста?") })
        clickText(decor, "Сбросить")
        idle(400)
        assertFalse(isDialogActive())
        assertTrue(AppController.strategies.results.isEmpty())
        assertEquals(0L, AppController.prefs.lastTestAt)
        assertEquals("", AppController.prefs.lastTestSummary)
        assertTrue(AppController.strategies.strategies.size >= 60)
    }

    @Test
    fun updatesManifestDialogAndAutoUpdateToggle() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val activity = controller.get()
        // A first install with no saved override should use the built-in channel.
        activity.getSharedPreferences("zapret_tv", 0).edit()
            .remove("apk_manifest_url").commit()
        val expectedDefaultManifest = if (BuildConfig.DEBUG) {
            Prefs.DEFAULT_DEVELOPER_APK_MANIFEST_URL
        } else {
            Prefs.DEFAULT_APK_MANIFEST_URL
        }
        assertEquals(expectedDefaultManifest, AppController.prefs.apkManifestUrl)
        assertTrue(AppController.prefs.usesDefaultApkManifestUrl)
        if (BuildConfig.DEBUG) {
            // A legacy Developer install may have saved the Stable default URL.
            activity.getSharedPreferences("zapret_tv", 0).edit()
                .putString("apk_manifest_url", Prefs.DEFAULT_APK_MANIFEST_URL).commit()
            assertEquals(Prefs.DEFAULT_DEVELOPER_APK_MANIFEST_URL, AppController.prefs.apkManifestUrl)
            assertTrue(AppController.prefs.usesDefaultApkManifestUrl)
            activity.getSharedPreferences("zapret_tv", 0).edit().remove("apk_manifest_url").commit()
        }
        val container = contentContainer(activity)
        activity.navigate(ScreenId.UPDATES)
        idle()
        val root = container.getChildAt(0)

        // Stable and Developer builds must show their own built-in update channel.
        val expectedChannelLabel = if (BuildConfig.DEBUG) {
            "GitHub Developer • по умолчанию"
        } else {
            "GitHub Releases • по умолчанию"
        }
        assertTrue(allTexts(root).any { it.contains(expectedChannelLabel) })
        assertTrue(allTexts(root).contains("Проверить и обновить"))

        // Validation rejects non-http URLs without losing the default channel.
        clickText(root, "Источник обновлений APK")
        idle(400)
        var dialog = ShadowDialog.getLatestDialog()
        var decor = dialog.window!!.decorView
        var edit = allViews(decor).filterIsInstance<EditText>().first()
        edit.setText("http://bad")
        clickText(decor, "Сохранить")
        idle(250)
        assertTrue(isDialogActive())
        assertEquals(expectedDefaultManifest, AppController.prefs.apkManifestUrl)
        assertTrue(allTexts(decor).any { it.contains("HTTPS") })

        edit.setText("https://example.com/update.json")
        clickText(decor, "Сохранить")
        idle(400)
        assertFalse(isDialogActive())
        assertEquals("https://example.com/update.json", AppController.prefs.apkManifestUrl)
        assertTrue(allTexts(root).contains("example.com/update.json"))

        // Clear the manifest URL.
        clickText(root, "Источник обновлений APK")
        idle(400)
        dialog = ShadowDialog.getLatestDialog()
        decor = dialog.window!!.decorView
        edit = allViews(decor).filterIsInstance<EditText>().first()
        assertEquals("https://example.com/update.json", edit.text.toString())
        edit.setText("")
        clickText(decor, "Сохранить")
        idle(400)
        assertEquals("", AppController.prefs.apkManifestUrl)
        assertFalse(AppController.prefs.usesDefaultApkManifestUrl)
        assertTrue(allTexts(root).contains("выключено"))

        // Auto-update row toggles prefs.
        assertEquals(false, AppController.prefs.autoUpdate)
        clickText(root, "Автообновление")
        idle(350)
        assertTrue(AppController.prefs.autoUpdate)
        clickText(root, "Автообновление")
        idle(350)
        assertFalse(AppController.prefs.autoUpdate)

        // Update button starts a check (network fails gracefully in tests) and
        // the check state is cleared afterwards.
        clickText(root, "Проверить обновления сейчас")
        idle(300)
        assertTrue("check should be running after click", AppController.updateChecking)
        val deadline = System.currentTimeMillis() + 15_000
        while (AppController.updateChecking && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            idle(50)
        }
        idle(400)
        assertFalse("update check should finish", AppController.updateChecking)
        assertTrue(
            "summary updated after check: '${AppController.updateSummary}'",
            AppController.updateSummary.isNotBlank()
        )
        // The screen still renders after the check.
        assertTrue(allTexts(container.getChildAt(0)).contains("САМООБНОВЛЕНИЕ APK"))
    }

    @Test
    fun dashboardPowerCardStartsAndStopsVpnThroughConsent() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val activity = controller.get()
        val app = RuntimeEnvironment.getApplication()
        val container = contentContainer(activity)
        val dash = container.getChildAt(0)
        assertEquals(AppController.VpnState.STOPPED, AppController.vpnState)
        assertTrue(allTexts(dash).any { it.contains("Нажмите OK, чтобы включить") })

        // Tap the power card while stopped.
        val hint = allViews(dash).filterIsInstance<TextView>()
            .first { it.text.toString().contains("Нажмите OK, чтобы включить") }
        findClickableAncestor(hint)!!.performClick()
        idle(200)

        // VpnService.prepare() either returns a consent intent or null when
        // consent is already granted; handle both paths.
        val consent = shadowOf(activity).peekNextStartedActivityForResult()
        if (consent != null) {
            assertEquals(4101, consent.requestCode)
            shadowOf(activity).receiveResult(consent.intent, Activity.RESULT_OK, null)
            idle(300)
        }
        assertEquals(AppController.VpnState.STARTING, AppController.vpnState)
        val started = shadowOf(app).peekNextStartedService()
        assertNotNull("VPN service should be started", started)
        assertEquals(ZapretVpnService.ACTION_START, started!!.action)
        assertEquals(
            ZapretVpnService::class.java.name,
            started.component?.className
        )
        shadowOf(app).clearStartedServices()
        idle(400)
        val texts = allTexts(container.getChildAt(0))
        assertTrue("starting state visible: $texts", texts.contains("ЗАПУСК…"))

        // Tap again: cancels/stops the starting service.
        val launchText = allViews(container.getChildAt(0)).filterIsInstance<TextView>()
            .first { it.text.toString() == "ЗАПУСК…" && findClickableAncestor(it) != null }
        findClickableAncestor(launchText)!!.performClick()
        idle(300)
        assertEquals(AppController.VpnState.STOPPING, AppController.vpnState)
        val stop = shadowOf(app).peekNextStartedService()
        assertNotNull("stop intent should be sent", stop)
        assertEquals(ZapretVpnService.ACTION_STOP, stop!!.action)
        shadowOf(app).clearStartedServices()

        // Service reports stopped -> dashboard back to idle.
        AppController.onVpnStopped("Тестовая ошибка")
        idle(400)
        assertEquals(AppController.VpnState.STOPPED, AppController.vpnState)
        assertTrue(allTexts(container.getChildAt(0)).contains("Тестовая ошибка"))
        AppController.onVpnStopped(null)
        idle(200)
    }
}
