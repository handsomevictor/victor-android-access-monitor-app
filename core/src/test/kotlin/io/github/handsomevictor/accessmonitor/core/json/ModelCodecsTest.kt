package io.github.handsomevictor.accessmonitor.core.json

import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.set
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModelCodecsTest {

    private val record = AppRecord(
        packageName = "com.example.one",
        uid = 10_001,
        label = "One \"app\"\n中文",
        versionCode = 12,
        versionName = null,
        isSystem = false,
        hasLauncher = true,
        installer = null,
        signingSha256 = setOf("bb", "aa"),
        targetSdk = 37,
        firstInstall = 1_000,
        lastUpdate = 2_000,
    )

    @Test
    fun `变化记录 - 写出来的格式是固定的（改格式要写数据库迁移）`() {
        assertEquals(
            """{"type":"SpecialAccessChanged","packageName":"com.example.one","access":"DEFAULT_SMS","enabled":false}""",
            ChangeEventCodec.encode(ChangeEvent.SpecialAccessChanged("com.example.one", SpecialAccessType.DEFAULT_SMS, false)),
        )
        assertEquals(
            """{"type":"PermissionChanged","packageName":"com.example.one","permission":"p.CAMERA","new":{"granted":true,"protection":"DANGEROUS"}}""",
            ChangeEventCodec.encode(ChangeEvent.PermissionChanged("com.example.one", "p.CAMERA", null, PermissionState(true, Protection.DANGEROUS))),
        )
        assertEquals(
            """{"type":"Removed","app":{"packageName":"com.example.one","uid":10001,"label":"One \"app\"\n中文","versionCode":12,""" +
                """"isSystem":false,"hasLauncher":true,"signingSha256":["aa","bb"],"targetSdk":37,"firstInstall":1000,"lastUpdate":2000,"persistent":false}}""",
            ChangeEventCodec.encode(ChangeEvent.Removed(record)),
        )
        assertEquals(
            """[{"type":"NoLauncherIcon"},{"type":"Access","op":"android:camera","time":5,"background":true},{"type":"NotUsed","windowDays":7}]""",
            EvidenceCodec.encode(listOf(Evidence.NoLauncherIcon, Evidence.Access("android:camera", 5, true), Evidence.NotUsed(7, null))),
        )
    }

    @Test
    fun `读 - 多出来的字段忽略，null 和没有这个字段一样`() {
        val text = """{"type":"PermissionChanged","packageName":"com.example.one","permission":"p.CAMERA","old":null,""" +
            """"new":{"granted":true,"protection":"DANGEROUS","later":1},"addedLater":[1,2]}"""
        assertEquals(
            ChangeEvent.PermissionChanged("com.example.one", "p.CAMERA", null, PermissionState(true, Protection.DANGEROUS)),
            ChangeEventCodec.decode(text),
        )
        assertEquals(listOf(Evidence.Installer(null)), EvidenceCodec.decode("""[{"type":"Installer","packageName":null,"x":true}]"""))
    }

    @Test
    fun `读 - 内容不对都抛 JsonException`() {
        val badEvents = listOf(
            "", "[]", "1", "{}", """{"type":1}""", """{"type":"Nope"}""",
            """{"type":"SpecialAccessChanged","packageName":"a","access":"NOPE","enabled":true}""",
            """{"type":"SpecialAccessChanged","packageName":"a","access":"OVERLAY"}""",
            """{"type":"SpecialAccessChanged","packageName":"a","access":"OVERLAY","enabled":"yes"}""",
            """{"type":"SpecialAccessChanged","packageName":5,"access":"OVERLAY","enabled":true}""",
            """{"type":"FirstBackgroundAccess","packageName":"a","category":"CAMERA","op":"x","time":1.5}""",
            """{"type":"SignatureChanged","packageName":"a","old":["aa",1],"new":[]}""",
            """{"type":"SignatureChanged","packageName":"a","old":"aa","new":[]}""",
            // 模型自己的检查: 新旧不能都没有，也不能相同。
            """{"type":"PermissionChanged","packageName":"a","permission":"p"}""",
            """{"type":"PermissionChanged","packageName":"a","permission":"p","old":{"granted":true,"protection":"NORMAL"},"new":{"granted":true,"protection":"NORMAL"}}""",
            """{"type":"Removed","app":[]}""",
            ChangeEventCodec.encode(ChangeEvent.Removed(record)).replace("\"uid\":10001", "\"uid\":4294967296"),
            ChangeEventCodec.encode(ChangeEvent.Removed(record)).replace("\"label\":", "\"lable\":"),
            ChangeEventCodec.encode(ChangeEvent.Installed(AppState(record, specialAccess = setOf(SpecialAccessType.OVERLAY)))).replace("OVERLAY", "NOPE"),
        )
        for (text in badEvents) {
            assertThrows(JsonException::class.java, { ChangeEventCodec.decode(text) }, "应该拒绝: $text")
        }
        val badEvidence = listOf(
            "", "{}", "[1]", """[{"type":"Nope"}]""", """[{"type":"Access","op":"x","time":1}]""",
            """[{"type":"Traffic","bytes":1,"windowDays":99999999999,"backgroundOnly":true}]""",
            """[{"type":"Special","access":"NOPE"}]""",
        )
        for (text in badEvidence) {
            assertThrows(JsonException::class.java, { EvidenceCodec.decode(text) }, "应该拒绝: $text")
        }
    }

    // ---------------------------------------------------------------- property test

    private val text: Arb<String> = Arb.list(Arb.element('a', '.', '"', '\\', '\n', '中', '\uD83D', '\uDE00', ' ', '\u0000'), 0..6).map { it.joinToString("") }
    private val digests: Arb<Set<String>> = Arb.set(Arb.element("aa", "bb", "cc", "AA", ""), 0..3)

    private val anyRecord: Arb<AppRecord> = arbitrary {
        Generators.appRecord().bind().copy(
            label = text.bind(),
            versionName = text.orNull(0.3).bind(),
            installer = text.orNull(0.3).bind(),
            sharedUserId = text.orNull(0.5).bind(),
            signingSha256 = digests.bind(),
            uid = Arb.int().bind(),
            versionCode = Arb.long().bind(),
        )
    }

    private val changeEvent: Arb<ChangeEvent> = arbitrary {
        val name = Generators.packageName.bind()
        when (Arb.int(0..7).bind()) {
            0 -> ChangeEvent.Installed(Generators.appState().bind().copy(app = anyRecord.bind()))
            1 -> ChangeEvent.Removed(anyRecord.bind())
            2 -> ChangeEvent.Updated(anyRecord.bind(), anyRecord.bind())
            3 -> ChangeEvent.InfoChanged(anyRecord.bind(), anyRecord.bind())
            4 -> ChangeEvent.SignatureChanged(name, digests.bind(), digests.bind())
            5 -> {
                val old = Generators.permissionState.orNull(0.3).bind()
                val new = Generators.permissionState.orNull(0.3).bind()
                if (old == new) {
                    ChangeEvent.PermissionChanged(name, text.bind(), null, PermissionState(true, Protection.NORMAL))
                } else {
                    ChangeEvent.PermissionChanged(name, text.bind(), old, new)
                }
            }
            6 -> ChangeEvent.SpecialAccessChanged(name, Arb.enum<SpecialAccessType>().bind(), Arb.boolean().bind())
            else -> ChangeEvent.FirstBackgroundAccess(name, Arb.enum<DataCategory>().bind(), text.bind(), Arb.long().bind())
        }
    }

    private val evidence: Arb<Evidence> = arbitrary {
        when (Arb.int(0..11).bind()) {
            0 -> Evidence.KnownCollector(text.bind(), text.bind())
            1 -> Evidence.NoLauncherIcon
            2 -> Evidence.GrantedPermission(text.bind(), Arb.long().orNull(0.5).bind())
            3 -> Evidence.DeniedPermission(text.bind(), Arb.long().bind())
            4 -> Evidence.Access(text.bind(), Arb.long().bind(), Arb.boolean().bind())
            5 -> Evidence.Special(Arb.enum<SpecialAccessType>().bind())
            6 -> Evidence.Traffic(Arb.long().bind(), Arb.int().bind(), Arb.boolean().bind())
            7 -> Evidence.RegularUpload(Arb.int().bind(), Arb.int().bind(), Arb.long().bind())
            8 -> Evidence.NotUsed(Arb.int().bind(), Arb.long().orNull(0.5).bind())
            9 -> Evidence.SignatureChange(digests.bind(), digests.bind(), Arb.long().bind())
            10 -> Evidence.Installer(text.orNull(0.5).bind())
            else -> Evidence.PersistentSystemUid(text.bind())
        }
    }

    @Test
    fun `PT-28 任意的变化记录写出去再读回来完全一样`() {
        val seen = HashSet<String>()
        PropTest.forAll(changeEvent) { event ->
            val encoded = ChangeEventCodec.encode(event)
            assertEquals(event, ChangeEventCodec.decode(encoded))
            assertEquals(encoded, ChangeEventCodec.encode(ChangeEventCodec.decode(encoded)))
            assertTrue(encoded.startsWith("{\"type\":\"${ChangeEventCodec.type(event)}\""), encoded)
            seen += ChangeEventCodec.type(event)
        }
        assertEquals(8, seen.size, "八种变化都应该生成到: $seen")
    }

    @Test
    fun `PT-28 任意的一组依据写出去再读回来完全一样`() {
        val seen = HashSet<String>()
        PropTest.forAll(Arb.list(evidence, 0..6)) { list ->
            val encoded = EvidenceCodec.encode(list)
            assertEquals(list, EvidenceCodec.decode(encoded))
            list.forEach { seen += it::class.simpleName!! }
        }
        assertEquals(12, seen.size, "十二种依据都应该生成到: $seen")
    }

    @Test
    fun `PT-28 把合法的文本随便改坏，要么读成功，要么抛 JsonException`() {
        PropTest.forAll(changeEvent, Arb.int(0..400), Arb.element("", "\"", "}", "x", "1", ",", "null")) { event, at, insert ->
            val encoded = ChangeEventCodec.encode(event)
            val cut = at % (encoded.length + 1)
            val broken = encoded.substring(0, cut) + insert + encoded.substring(minOf(encoded.length, cut + 1))
            try {
                assertEquals(ChangeEventCodec.type(ChangeEventCodec.decode(broken)).isNotEmpty(), true)
            } catch (expected: JsonException) {
                assertTrue(expected.message!!.isNotEmpty())
            }
        }
    }
}
