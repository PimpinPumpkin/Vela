package app.vela.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NurseSerifuTest {
    private fun serif(
        text: String,
        infoFreq: Int = 2,
        hour: Int = 10,
        greetingDue: Boolean = false,
        restDue: Boolean = false,
    ): String = NurseSerifu.transform(text, serif = true, infoFreq, hour, greetingDue, restDue)

    @Test fun turnInstructionIsSoftenedAndNumbersJoined() {
        assertEquals("500メートル先、右に曲がりますね", serif("500 メートル先、右に曲がります"))
        assertEquals("目的地は左側ですね", serif("目的地は左側です"))
        assertEquals("左側の車線を進んでくださいね", serif("左側の車線を進んでください"))
    }

    @Test fun serifOffOnlyNormalizes() {
        assertEquals(
            "500メートル先、右に曲がります",
            NurseSerifu.transform("500 メートル先、右に曲がります", serif = false, 2, 10, false, false),
        )
    }

    @Test fun startGreetingByTimeOfDay() {
        val morning = serif("ナビを開始します。500 メートル先、右に曲がります", greetingDue = true)
        assertTrue(morning.startsWith("おはようございます。ナースロボ・タイプＴです。"))
        assertTrue(morning.contains("ナビを開始しますね。500メートル先、右に曲がりますね"))
        assertTrue(serif("ナビを開始します。直進します", hour = 14, greetingDue = true).startsWith("こんにちは"))
        assertTrue(serif("ナビを開始します。直進します", hour = 21, greetingDue = true).startsWith("こんばんは"))
        // 少なめ (1) has no greeting; 標準 (2) greets only when due.
        assertFalse(serif("ナビを開始します。直進します", infoFreq = 1, greetingDue = true).contains("ナースロボ"))
        assertFalse(serif("ナビを開始します。直進します", greetingDue = false).contains("ナースロボ"))
        // 多め (3) asks after the driver's condition.
        assertTrue(serif("ナビを開始します。直進します", infoFreq = 3, greetingDue = true).contains("体調はいかがですか"))
    }

    @Test fun arrivalLinesByInfoFreq() {
        assertEquals(
            "目的地に到着しました。お疲れさまです。温かいミルクでも飲んで、少し休んでくださいね",
            serif("目的地に到着しました"),
        )
        assertEquals("目的地に到着しました。お疲れさまです", serif("目的地に到着しました", infoFreq = 1))
        assertEquals("目的地に到着しました", serif("目的地に到着しました", infoFreq = 0))
    }

    @Test fun rerouteAndFasterRoute() {
        assertEquals("別の経路をご案内しますね。少しだけお待ちくださいね", serif("ルートを再検索しています"))
        assertEquals("ルートを再検索していますね", serif("ルートを再検索しています", infoFreq = 0))
        assertTrue(
            serif("より速いルートに切り替えます。300 メートル先、左に曲がります")
                .startsWith("より速いルートが見つかりました。そちらでご案内しますね。300メートル先"),
        )
    }

    @Test fun congestionAndRest() {
        assertTrue(serif("この先、渋滞しています").contains("肩の力を抜いて待ちましょうね"))
        assertFalse(serif("この先、渋滞しています", infoFreq = 1).contains("肩の力"))
        assertTrue(serif("2キロメートル直進します", infoFreq = 3, restDue = true).contains("休憩しませんか"))
        assertTrue(NurseSerifu.restFits("500メートル先、右に曲がります"))
        assertFalse(NurseSerifu.restFits("右に曲がります"))
        assertFalse(NurseSerifu.restFits("目的地に到着しました"))
    }

    @Test fun splitAtSentencesAndLongClauses() {
        val frags = NurseSerifu.splitFragments("おはようございます。ナビを開始しますね。500メートル先、右に曲がりますね")
        assertEquals(listOf("おはようございます。", "ナビを開始しますね。", "500メートル先、右に曲がりますね"), frags.map { it.first })
        assertTrue(frags[0].second > 0f)
        assertEquals(0f, frags.last().second)

        val long = NurseSerifu.splitFragments("この先の交差点を過ぎて、しばらく直進したあと、左側のランプに入りますね")
        assertTrue(long.size > 1)
        assertTrue(long.dropLast(1).all { it.first.endsWith("、") })

        assertEquals(listOf("右に曲がりますね"), NurseSerifu.splitFragments("右に曲がりますね").map { it.first })
    }
}
