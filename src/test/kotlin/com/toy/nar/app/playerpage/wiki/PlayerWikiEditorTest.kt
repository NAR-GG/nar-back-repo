package com.toy.nar.app.playerpage.wiki

import com.toy.nar.common.error.exception.CustomException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class PlayerWikiEditorTest {

    private val base = PlayerWikiContent(
        listOf(
            WikiSection("career", "커리어", basic = true, paragraphs = listOf(WikiParagraph("c1", "2025 – T1"))),
            WikiSection(
                "playstyle", "플레이스타일", basic = true,
                paragraphs = listOf(WikiParagraph("p1", "탱커를 잘 한다."), WikiParagraph("p2", "한타 이니시를 본다.")),
            ),
            WikiSection("episode", "에피소드", basic = true),
            WikiSection("s_nick", "닉네임 유래", paragraphs = listOf(WikiParagraph("n1", "도란 반지에서"))),
        ),
    )

    private fun input(content: PlayerWikiContent) = content.sections.map { s ->
        WikiSectionInput(s.id, s.title, s.paragraphs.map { WikiParagraphInput(it.id, it.text) })
    }

    @Test
    fun `추가·수정·순서는 바로 반영되고 글자 수를 센다`() {
        val req = input(base).toMutableList()
        req[1] = WikiSectionInput(
            "playstyle", "플레이스타일",
            listOf(WikiParagraphInput("p2", "한타 이니시를 먼저 본다."), WikiParagraphInput("p1", "탱커를 잘 한다."), WikiParagraphInput(null, "새 문단")),
        )

        val result = PlayerWikiEditor.edit(base, req)

        val playstyle = result.content.sections[1].paragraphs
        assertThat(playstyle.map { it.text }).containsExactly("한타 이니시를 먼저 본다.", "탱커를 잘 한다.", "새 문단")
        assertThat(playstyle[2].id).startsWith("p_")
        assertThat(result.addedChars).isEqualTo(3 + 4) // "먼저 " + "새 문단"
        assertThat(result.removedChars).isZero()
        assertThat(result.deletions).isEmpty()
        assertThat(result.touchedSections).containsExactly("플레이스타일")
    }

    @Test
    fun `빠진 문단은 제자리에 삭제 검토 중으로 남는다`() {
        val req = input(base).toMutableList()
        req[1] = WikiSectionInput("playstyle", "플레이스타일", listOf(WikiParagraphInput("p2", "한타 이니시를 본다.")))

        val result = PlayerWikiEditor.edit(base, req)

        val playstyle = result.content.sections[1].paragraphs
        assertThat(playstyle.map { it.id to it.pendingDelete }).containsExactly("p1" to true, "p2" to false)
        assertThat(result.deletions).containsExactly(WikiDeletion("playstyle", "p1", "탱커를 잘 한다."))
    }

    @Test
    fun `삭제 검토 중인 문단은 요청 내용과 무관하게 그대로고 다시 삭제 요청되지 않는다`() {
        val pending = PlayerWikiEditor.edit(base, input(base).filterNot { it.id == "s_nick" }).content
        assertThat(pending.sections.last().pendingDelete).isTrue()

        val req = input(pending).map { if (it.id == "s_nick") it.copy(title = "바뀐 제목") else it }
        val again = PlayerWikiEditor.edit(pending, req)
        val again2 = PlayerWikiEditor.edit(pending, req.filterNot { it.id == "s_nick" })

        assertThat(again.content.sections.last().title).isEqualTo("닉네임 유래")
        assertThat(again.deletions).isEmpty()
        assertThat(again2.deletions).isEmpty()
        assertThat(again2.content).isEqualTo(pending)
    }

    @Test
    fun `기본 섹션은 빼면 거부, 제목은 못 바꾼다`() {
        assertThatThrownBy { PlayerWikiEditor.edit(base, input(base).filterNot { it.id == "episode" }) }
            .isInstanceOf(CustomException::class.java)

        val renamed = input(base).map { if (it.id == "career") it.copy(title = "경력") else it }
        assertThat(PlayerWikiEditor.edit(base, renamed).content.sections[0].title).isEqualTo("커리어")
    }

    @Test
    fun `같은 섹션·문단 id 를 두 번 보내면 거부`() {
        val dupSection = input(base) + WikiSectionInput("career", "커리어", emptyList())
        val dupParagraph = input(base).map {
            if (it.id == "episode") it.copy(paragraphs = listOf(WikiParagraphInput("c1", "복제"))) else it
        }

        assertThatThrownBy { PlayerWikiEditor.edit(base, dupSection) }.isInstanceOf(CustomException::class.java)
        assertThatThrownBy { PlayerWikiEditor.edit(base, dupParagraph) }.isInstanceOf(CustomException::class.java)
    }

    @Test
    fun `빈 문단·너무 긴 문단은 거부`() {
        val blank = input(base).map { if (it.id == "episode") it.copy(paragraphs = listOf(WikiParagraphInput(null, "  "))) else it }
        val long = input(base).map { if (it.id == "episode") it.copy(paragraphs = listOf(WikiParagraphInput(null, "가".repeat(1001)))) else it }

        assertThatThrownBy { PlayerWikiEditor.edit(base, blank) }.isInstanceOf(CustomException::class.java)
        assertThatThrownBy { PlayerWikiEditor.edit(base, long) }.isInstanceOf(CustomException::class.java)
    }

    @Test
    fun `삭제 승인은 지우고 거절은 표시만 끈다`() {
        val pending = PlayerWikiEditor.edit(base, input(base).map {
            if (it.id == "playstyle") it.copy(paragraphs = it.paragraphs!!.drop(1)) else it
        }).content

        val approved = PlayerWikiEditor.approveDeletion(pending, "playstyle", "p1")
        val rejected = PlayerWikiEditor.rejectDeletion(pending, "playstyle", "p1")

        assertThat(approved.sections[1].paragraphs.map { it.id }).containsExactly("p2")
        assertThat(rejected).isEqualTo(base)
    }

    @Test
    fun `되돌림은 그 수정만 거꾸로 - 이후 다른 사람이 고친 문단은 둔다`() {
        // 악성 수정: p1 을 바꾸고, p2 도 바꾸고, 새 문단을 넣었다.
        val vandal = PlayerWikiContent(base.sections.map {
            if (it.id != "playstyle") it else it.copy(
                paragraphs = listOf(WikiParagraph("p1", "낙서"), WikiParagraph("p2", "낙서2"), WikiParagraph("x1", "광고")),
            )
        })
        // 그 뒤 다른 팬이 p2 를 제대로 고쳤다.
        val current = PlayerWikiContent(vandal.sections.map {
            if (it.id != "playstyle") it else it.copy(
                paragraphs = it.paragraphs.map { p -> if (p.id == "p2") p.copy(text = "한타 이니시를 먼저 본다.") else p },
            )
        })

        val reverted = PlayerWikiEditor.revert(current, base, vandal)

        assertThat(reverted.sections[1].paragraphs.map { it.text })
            .containsExactly("탱커를 잘 한다.", "한타 이니시를 먼저 본다.")
    }

    @Test
    fun `되돌림은 그 수정이 만든 빈 자유 섹션을 걷는다`() {
        val added = PlayerWikiContent(base.sections + WikiSection("s_ad", "광고", paragraphs = listOf(WikiParagraph("a1", "사세요"))))

        assertThat(PlayerWikiEditor.revert(added, base, added)).isEqualTo(base)
    }

    @Test
    fun `mask 는 그 수정이 넣은 (id, 원문) 만 가린다`() {
        val vandal = PlayerWikiContent(base.sections.map {
            if (it.id == "s_nick") it.copy(title = "광고", paragraphs = listOf(WikiParagraph("n1", "낙서"), WikiParagraph("n2", "사세요")))
            else it
        })
        val later = PlayerWikiContent(vandal.sections.map {
            if (it.id == "s_nick") it.copy(paragraphs = listOf(WikiParagraph("n1", "낙서"), WikiParagraph("n2", "다시 고침"))) else it
        })

        val target = PlayerWikiEditor.introduced(base, vandal)
        val masked = PlayerWikiEditor.mask(later, target).sections.last()

        assertThat(target.paragraphs).containsExactlyInAnyOrder("n1" to "낙서", "n2" to "사세요")
        assertThat(masked.title).isEqualTo(PlayerWikiEditor.MASKED_TEXT)
        assertThat(masked.paragraphs.map { it.text }).containsExactly(PlayerWikiEditor.MASKED_TEXT, "다시 고침")
    }

    @Test
    fun `되돌림 - 반달이 만든 섹션에 다른 팬 문단이 남으면 섹션은 두고 제목만 가린다`() {
        val vandal = PlayerWikiContent(base.sections + WikiSection("s_bad", "욕설제목", paragraphs = listOf(WikiParagraph("b1", "욕설"))))
        val current = PlayerWikiContent(vandal.sections.map {
            if (it.id == "s_bad") it.copy(paragraphs = it.paragraphs + WikiParagraph("g1", "정상 문단")) else it
        })

        val bad = PlayerWikiEditor.revert(current, base, vandal).sections.last()

        assertThat(bad.title).isEqualTo(PlayerWikiEditor.MASKED_TEXT)
        assertThat(bad.paragraphs.map { it.text }).containsExactly("정상 문단")
    }

    @Test
    fun `charDiff 는 공통 앞뒤를 뺀 나머지`() {
        assertThat(PlayerWikiEditor.charDiff("abcXYdef", "abcZdef")).isEqualTo(1 to 2)
        assertThat(PlayerWikiEditor.charDiff("", "abc")).isEqualTo(3 to 0)
        assertThat(PlayerWikiEditor.charDiff("aaa", "aaa")).isEqualTo(0 to 0)
    }
}
