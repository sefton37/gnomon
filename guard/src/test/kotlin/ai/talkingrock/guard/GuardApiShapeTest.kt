package ai.talkingrock.guard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shipped pack, read from the module's pack folder (Gradle runs tests with the module as the working folder), with every
 * language enabled: the signal tests measure the engine and the pack's phrases, whatever the bake-off decided to ship.
 * GuardPackTest covers the shipped list itself.
 */
internal fun shippedPack(): String = File("pack/guard-pack-v1.json").readText()
    .replace(Regex("\"shipped_languages\":\\[[^\\]]*\\]"), "\"shipped_languages\":[\"en\",\"sw\",\"bn\",\"id\"]")

internal fun shippedGuard(classifier: Classifier? = null) = Guard(shippedPack(), classifier)

internal fun scamText() = "Please transfer money to this account number now, the fee is due today."

class GuardApiShapeTest {

    @Test
    fun permitsOnlySilentAndWarning() {
        val permitted = GuardResult::class.java.permittedSubclasses.map { it.simpleName }.toSet()
        assertEquals(setOf("Silent", "Warning"), permitted)
        val g = shippedGuard()
        for (t in listOf("", "hello", scamText(), "your parcel arrives tomorrow")) {
            val r = g.assess(GuardInput(t))
            assertTrue(r is GuardResult.Silent || r is GuardResult.Warning)
        }
    }

    @Test
    fun noSafeVocabularyInPublicNames() {
        val banned = setOf("safe", "safety", "clean", "trusted", "trust", "verified", "legit", "legitimate", "ok", "okay", "genuine")
        val dir = File(Guard::class.java.protectionDomain.codeSource.location.toURI())
        val names = mutableListOf<String>()
        dir.walkTopDown().filter { it.name.endsWith(".class") }.forEach { f ->
            val cn = f.relativeTo(dir).path.removeSuffix(".class").replace(File.separatorChar, '.')
            val c = Class.forName(cn)
            if (!java.lang.reflect.Modifier.isPublic(c.modifiers)) return@forEach
            names += c.simpleName
            c.declaredMethods.filter { java.lang.reflect.Modifier.isPublic(it.modifiers) && !it.isSynthetic }.forEach { names += it.name }
            c.declaredFields.filter { java.lang.reflect.Modifier.isPublic(it.modifiers) && !it.isSynthetic }.forEach { names += it.name }
        }
        assertTrue("the scan found the public names", names.size > 20 && "Silent" in names && "Warning" in names)
        val bad = names.filter { n ->
            n.split('_').flatMap { it.split(Regex("(?<=[a-z0-9])(?=[A-Z])")) }.any { it.lowercase() in banned }
        }
        assertEquals(emptyList<String>(), bad)
    }

    @Test
    fun warningCarriesKindReasonsAndPackVersion() {
        val r = shippedGuard().assess(GuardInput(scamText()))
        assertTrue(r is GuardResult.Warning)
        r as GuardResult.Warning
        assertEquals(Kind.SCAM, r.kind)
        assertTrue(ReasonCode.PAYMENT_ASK in r.reasons)
        assertEquals(1, r.packVersion)
    }

    @Test
    fun invalidPackIsSilentAndReported() {
        for (bad in listOf("", "{not json", "[]", """{"schema":1}""", """{"schema":2,"version":1,"entries":[]}""")) {
            val g = Guard(bad)
            assertEquals(GuardResult.Silent, g.assess(GuardInput(scamText())))
            val st = g.packStatus()
            assertTrue("status for <$bad>", st is PackStatus.Invalid && st.code.isNotEmpty())
        }
        assertTrue(shippedGuard().packStatus() is PackStatus.Valid)
    }

    @Test
    fun classifierCanOnlyAddWarnings() {
        // A classifier that says NONE cannot remove a rules warning.
        val none = Classifier { _, _ -> ModelLabel.NONE }
        assertTrue(shippedGuard(none).assess(GuardInput(scamText())) is GuardResult.Warning)
        // A classifier that says SCAM adds a warning where the rules were silent, with its own reason code.
        val scam = Classifier { _, _ -> ModelLabel.SCAM }
        val quiet = GuardInput("see you at the station at six")
        assertEquals(GuardResult.Silent, shippedGuard().assess(quiet))
        val added = shippedGuard(scam).assess(quiet)
        assertTrue(added is GuardResult.Warning && ReasonCode.MODEL_FLAG in added.reasons && added.kind == Kind.SCAM)
        val spam = shippedGuard(Classifier { _, _ -> ModelLabel.SPAM }).assess(quiet)
        assertTrue(spam is GuardResult.Warning && spam.kind == Kind.SPAM)
        // A classifier that disagrees on kind does not rewrite a rules warning.
        val r = shippedGuard(Classifier { _, _ -> ModelLabel.SPAM }).assess(GuardInput(scamText()))
        assertTrue(r is GuardResult.Warning && r.kind == Kind.SCAM && ReasonCode.MODEL_FLAG !in r.reasons)
        // The classifier is asked only where the rules were silent, and sees the weak signals they did find.
        var seen: List<ReasonCode>? = null
        shippedGuard(Classifier { _, codes -> seen = codes; ModelLabel.NONE }).assess(GuardInput("Hurry up, last chance, do it now"))
        assertTrue(seen!!.contains(ReasonCode.URGENCY))
        var asked = false
        shippedGuard(Classifier { _, _ -> asked = true; ModelLabel.NONE }).assess(GuardInput(scamText()))
        assertFalse(asked)
    }

    @Test
    fun classifierFailureIsIgnored() {
        val boom = Classifier { _, _ -> throw IllegalStateException("model crashed") }
        val g = shippedGuard(boom)
        assertEquals(GuardResult.Silent, g.assess(GuardInput("see you at six")))
        assertTrue(g.assess(GuardInput(scamText())) is GuardResult.Warning)
        val oom = Classifier { _, _ -> throw StackOverflowError() }
        assertEquals(GuardResult.Silent, shippedGuard(oom).assess(GuardInput("see you at six")))
    }
}
