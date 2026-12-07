package com.toy.nar.app.playerpage.wiki

import com.toy.nar.common.error.ErrorCode
import com.toy.nar.common.error.exception.CustomException
import java.util.UUID

/**
 * 팬 위키 본문. `player_wiki.content` 와 이력 스냅샷에 JSON 으로 들어간다.
 *
 * 문단(paragraph) 단위로만 편집한다 — 서식 툴바가 없다(2026-11-28 결정). 순서는 리스트 순서 그대로다.
 * [WikiParagraph.pendingDelete]·[WikiSection.pendingDelete] 는 "삭제 검토 중" 표시다. 서버만 켜고 끈다.
 */
data class PlayerWikiContent(val sections: List<WikiSection>) {

    companion object {
        /** 지울 수 없는 기본 섹션. id 가 고정이라 앱이 아이콘·순서를 붙일 수 있다. */
        val BASIC_SECTIONS = linkedMapOf("career" to "커리어", "playstyle" to "플레이스타일", "episode" to "에피소드")

        val EMPTY = PlayerWikiContent(BASIC_SECTIONS.map { (id, title) -> WikiSection(id, title, basic = true) })
    }
}

data class WikiSection(
    val id: String,
    val title: String,
    val basic: Boolean = false,
    val pendingDelete: Boolean = false,
    val paragraphs: List<WikiParagraph> = emptyList(),
)

data class WikiParagraph(
    val id: String,
    val text: String,
    val pendingDelete: Boolean = false,
)

/** 앱이 보내는 편집 결과. id 가 null(또는 모르는 id)이면 새로 만든 것이다. */
data class WikiSectionInput(val id: String?, val title: String?, val paragraphs: List<WikiParagraphInput>?)

data class WikiParagraphInput(val id: String?, val text: String?)

/** 빠진 문단·섹션 = 삭제 요청. 지우지 않고 pendingDelete 로 남겨 검수 큐에 올린다. */
data class WikiDeletion(val sectionId: String, val paragraphId: String?, val preview: String)

data class WikiEditResult(
    val content: PlayerWikiContent,
    val deletions: List<WikiDeletion>,
    val addedChars: Int,
    val removedChars: Int,
    /** 바뀐 섹션 제목들(이력 한 줄 "플레이스타일 · ..."). 바뀐 게 없으면 빈 목록. */
    val touchedSections: List<String>,
)

/**
 * 편집 병합 규칙.
 * - 추가·수정·순서 변경은 바로 반영한다.
 * - 요청에서 빠진 문단·자유 섹션은 삭제 검토 중으로 남긴다. 기본 섹션은 빠지면 거부한다.
 * - 이미 삭제 검토 중인 문단·섹션은 요청 내용과 무관하게 그대로 둔다(검수 결과로만 바뀐다).
 * - 기본 섹션 제목은 바꿀 수 없다.
 */
object PlayerWikiEditor {

    const val MAX_SECTIONS = 20
    const val MAX_PARAGRAPHS_PER_SECTION = 50
    const val MAX_PARAGRAPH_LENGTH = 1000
    const val MAX_TITLE_LENGTH = 30
    /** 위키 전체 글자 수 상한. 저장마다 리비전에 전체 스냅샷이 남아서 묶어 둔다. */
    const val MAX_TOTAL_CHARS = 30_000

    fun edit(current: PlayerWikiContent, input: List<WikiSectionInput>): WikiEditResult {
        if (input.size > MAX_SECTIONS) invalid()
        // 같은 id 를 두 번 보내면 두 번째가 새 섹션·문단으로 복제된다 — 앱 버그라 거부한다.
        val sectionIds = input.mapNotNull { it.id }
        val paragraphIds = input.flatMap { it.paragraphs.orEmpty() }.mapNotNull { it.id }
        if (sectionIds.size != sectionIds.toSet().size || paragraphIds.size != paragraphIds.toSet().size) invalid()
        val currentById = current.sections.associateBy { it.id }
        val requestedIds = input.mapNotNull { it.id }.toSet()
        if (current.sections.any { it.basic && it.id !in requestedIds }) invalid() // 기본 섹션은 못 지운다

        val deletions = mutableListOf<WikiDeletion>()
        var added = 0
        var removed = 0
        val touched = linkedSetOf<String>()
        val seenSectionIds = mutableSetOf<String>()
        val seenParagraphIds = mutableSetOf<String>()

        val edited = input.map { sectionInput ->
            val existing = sectionInput.id?.let(currentById::get)?.takeIf { seenSectionIds.add(it.id) }
            if (existing?.pendingDelete == true) return@map existing

            val title = if (existing?.basic == true) existing.title else normalizeTitle(sectionInput.title)
            val oldParagraphs = existing?.paragraphs.orEmpty()
            val oldById = oldParagraphs.associateBy { it.id }
            val paragraphInputs = sectionInput.paragraphs.orEmpty()
            if (paragraphInputs.size > MAX_PARAGRAPHS_PER_SECTION) invalid()

            val kept = paragraphInputs.map { p ->
                val old = p.id?.let(oldById::get)?.takeIf { seenParagraphIds.add(it.id) }
                when {
                    old?.pendingDelete == true -> old
                    old != null -> {
                        val text = normalizeText(p.text)
                        val (a, r) = charDiff(old.text, text)
                        added += a; removed += r
                        if (a + r > 0) touched += title
                        old.copy(text = text)
                    }
                    else -> {
                        val text = normalizeText(p.text)
                        added += text.length
                        touched += title
                        WikiParagraph(newId("p"), text)
                    }
                }
            }.toMutableList()

            // 빠진 문단 → 원래 자리 근처에 삭제 검토 중으로 되살린다.
            oldParagraphs.forEachIndexed { index, old ->
                if (kept.any { it.id == old.id }) return@forEachIndexed
                val pending = old.copy(pendingDelete = true)
                kept.add(index.coerceAtMost(kept.size), pending)
                if (!old.pendingDelete) {
                    deletions += WikiDeletion(existing!!.id, old.id, preview(old.text))
                    touched += title
                }
            }
            if (existing != null && existing.title != title) touched += title
            if (existing == null) touched += title

            WikiSection(
                id = existing?.id ?: newId("s"),
                title = title,
                basic = existing?.basic ?: false,
                paragraphs = kept,
            )
        }.toMutableList()

        // 빠진 자유 섹션 → 섹션째 삭제 검토 중.
        current.sections.forEachIndexed { index, old ->
            if (edited.any { it.id == old.id }) return@forEachIndexed
            edited.add(index.coerceAtMost(edited.size), old.copy(pendingDelete = true))
            if (!old.pendingDelete) {
                deletions += WikiDeletion(old.id, null, preview(old.title))
                touched += old.title
            }
        }

        val totalChars = edited.sumOf { s -> s.title.length + s.paragraphs.sumOf { it.text.length } }
        if (totalChars > MAX_TOTAL_CHARS) invalid()
        return WikiEditResult(PlayerWikiContent(edited), deletions, added, removed, touched.toList())
    }

    /** 삭제 승인: 대상을 본문에서 지운다. 대상이 이미 없으면 그대로. */
    fun approveDeletion(content: PlayerWikiContent, sectionId: String, paragraphId: String?): PlayerWikiContent =
        if (paragraphId == null) {
            PlayerWikiContent(content.sections.filterNot { it.id == sectionId && !it.basic })
        } else {
            mapSection(content, sectionId) { s -> s.copy(paragraphs = s.paragraphs.filterNot { it.id == paragraphId }) }
        }

    /** 삭제 거절: 삭제 검토 중 표시만 끈다. */
    fun rejectDeletion(content: PlayerWikiContent, sectionId: String, paragraphId: String?): PlayerWikiContent =
        mapSection(content, sectionId) { s ->
            if (paragraphId == null) s.copy(pendingDelete = false)
            else s.copy(paragraphs = s.paragraphs.map { if (it.id == paragraphId) it.copy(pendingDelete = false) else it })
        }

    /**
     * 신고 확정 되돌림: 리비전 하나([before] → [after])의 변경만 현재본에서 거꾸로 적용한다.
     * 그 뒤 다른 사람이 다시 고친 문단은 건드리지 않는다(현재 값이 [after] 와 같을 때만 되돌린다).
     * 그 리비전이 올린 삭제 요청은 호출하는 쪽이 거절 처리한다.
     */
    fun revert(current: PlayerWikiContent, before: PlayerWikiContent, after: PlayerWikiContent): PlayerWikiContent {
        val beforeSections = before.sections.associateBy { it.id }
        val afterSections = after.sections.associateBy { it.id }
        val sections = current.sections.mapNotNull { section ->
            val a = afterSections[section.id] ?: return@mapNotNull section
            val b = beforeSections[section.id]
            val beforeParagraphs = b?.paragraphs.orEmpty().associateBy { it.id }
            val afterParagraphs = a.paragraphs.associateBy { it.id }
            val paragraphs = section.paragraphs.mapNotNull { p ->
                val ap = afterParagraphs[p.id] ?: return@mapNotNull p
                if (p.text != ap.text) return@mapNotNull p // 이후에 누가 또 고쳤다
                val bp = beforeParagraphs[p.id] ?: return@mapNotNull null // 그 리비전이 추가한 문단
                p.copy(text = bp.text)
            }
            val title = when {
                section.title != a.title -> section.title // 이후 누가 제목을 고쳤다
                b != null -> b.title
                // 그 리비전이 만든 섹션인데 다른 팬이 문단을 보태 남는 경우 — 제목은 반달의 것이라 가린다.
                !section.basic -> MASKED_TEXT
                else -> section.title
            }
            // 그 리비전이 만든 섹션이 비었으면 섹션째 걷는다.
            if (b == null && paragraphs.isEmpty() && !section.basic) null
            else section.copy(title = title, paragraphs = paragraphs)
        }
        return PlayerWikiContent(sections)
    }

    const val MASKED_TEXT = "(신고로 가려진 내용)"

    /** 리비전 하나([before] → [after])가 새로 넣거나 바꾼 문단·섹션 제목. 신고 확정 때 이력에서 가릴 대상이다. */
    fun introduced(before: PlayerWikiContent, after: PlayerWikiContent): Introduced {
        val beforeTexts = before.sections.flatMap { it.paragraphs }.associate { it.id to it.text }
        val beforeTitles = before.sections.associate { it.id to it.title }
        return Introduced(
            paragraphs = after.sections.flatMap { it.paragraphs }
                .filter { beforeTexts[it.id] != it.text }.map { it.id to it.text }.toSet(),
            titles = after.sections.filter { !it.basic && beforeTitles[it.id] != it.title }.map { it.id to it.title }.toSet(),
        )
    }

    /** [introduced] 의 (id, 원문) 과 정확히 같은 문단·제목만 가린다. 그 뒤 다른 사람이 고친 값은 둔다. */
    fun mask(content: PlayerWikiContent, target: Introduced): PlayerWikiContent = PlayerWikiContent(
        content.sections.map { s ->
            s.copy(
                title = if ((s.id to s.title) in target.titles) MASKED_TEXT else s.title,
                paragraphs = s.paragraphs.map { p -> if ((p.id to p.text) in target.paragraphs) p.copy(text = MASKED_TEXT) else p },
            )
        },
    )

    data class Introduced(val paragraphs: Set<Pair<String, String>>, val titles: Set<Pair<String, String>>)

    /** 두 본문의 글자 수 차이(문단 id 기준). 되돌림 이력의 +/− 에 쓴다. */
    fun diff(old: PlayerWikiContent, new: PlayerWikiContent): Pair<Int, Int> {
        val oldTexts = old.sections.flatMap { it.paragraphs }.associate { it.id to it.text }
        val newTexts = new.sections.flatMap { it.paragraphs }.associate { it.id to it.text }
        var added = 0
        var removed = 0
        (oldTexts.keys + newTexts.keys).forEach { id ->
            val (a, r) = charDiff(oldTexts[id].orEmpty(), newTexts[id].orEmpty())
            added += a; removed += r
        }
        return added to removed
    }

    /** 공통 접두·접미를 뺀 나머지를 바뀐 글자로 본다. ponytail: 정확한 LCS 가 아니라 근사. 이력의 +/− 표시용이라 충분하다. */
    internal fun charDiff(old: String, new: String): Pair<Int, Int> {
        if (old == new) return 0 to 0
        val prefix = old.commonPrefixWith(new).length
        val suffix = old.substring(prefix).commonSuffixWith(new.substring(prefix)).length
        return (new.length - prefix - suffix) to (old.length - prefix - suffix)
    }

    private fun mapSection(content: PlayerWikiContent, sectionId: String, f: (WikiSection) -> WikiSection) =
        PlayerWikiContent(content.sections.map { if (it.id == sectionId) f(it) else it })

    private fun normalizeText(text: String?): String {
        val t = text?.trim().orEmpty()
        if (t.isEmpty() || t.length > MAX_PARAGRAPH_LENGTH) invalid()
        return t
    }

    private fun normalizeTitle(title: String?): String {
        val t = title?.trim().orEmpty()
        if (t.isEmpty() || t.length > MAX_TITLE_LENGTH) invalid()
        return t
    }

    private fun preview(text: String) = if (text.length <= 200) text else text.take(199) + "…"

    private fun newId(prefix: String) = prefix + "_" + UUID.randomUUID().toString().replace("-", "").take(10)

    private fun invalid(): Nothing = throw CustomException(ErrorCode.INVALID_INPUT_VALUE)
}
