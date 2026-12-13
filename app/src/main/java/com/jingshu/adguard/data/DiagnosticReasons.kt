package com.jingshu.adguard.data

/** 诊断原因码与场景码的唯一契约。 */
object DiagnosticReasons {
    const val NO_SAFE_SKIP_TARGET = "no_safe_skip_target"
    const val NO_SKIP_SEMANTIC_NODE = "no_skip_semantic_node"
    const val UNSAFE_SKIP_BOUNDS = "unsafe_skip_bounds"
    const val NO_AD_EVIDENCE = "no_ad_evidence"
    const val CLICK_NOT_ACCEPTED = "click_not_accepted"
    const val NO_SAFE_CLOSE_TARGET = "no_safe_close_target"
    const val CLICK_DISPATCHED = "click_dispatched"
    const val POLL_EXHAUSTED = "poll_exhausted"
    const val SKIP_DISPATCHED = "skip_dispatched"
    const val CLOSE_DISPATCHED = "close_dispatched"
    const val TARGET_GONE = "target_gone"
    const val TARGET_STILL_VISIBLE = "target_still_visible"
    const val TREE_INCOMPLETE_TIME = "tree_incomplete_time"
    const val TREE_INCOMPLETE_NODES = "tree_incomplete_nodes"
    const val TREE_INCOMPLETE_TEXT = "tree_incomplete_text"
    const val TREE_INCOMPLETE_CHILD = "tree_incomplete_child"
    const val TREE_INCOMPLETE_ACCESS = "tree_incomplete_access"
    const val CLOSE_SEMANTIC_MISMATCH = "close_semantic_mismatch"
    const val CLOSE_UNSAFE_BOUNDS = "close_unsafe_bounds"
    const val NO_AD_EVIDENCE_IN_WINDOW = "no_ad_evidence_in_window"
    const val DOWNLOAD_INDUCEMENT_NEARBY = "download_inducement_nearby"
    const val EVIDENCE_NOT_SCOPED = "evidence_not_scoped"
    const val CLOSE_TARGET_UNAVAILABLE = "close_target_unavailable"
    const val POPUP_SCREEN_UNAVAILABLE = "popup_screen_unavailable"
    const val POPUP_WAITING = "popup_waiting"
    const val POPUP_EXHAUSTED = "popup_exhausted"
    const val POPUP_CLICK_NOT_DISPATCHED = "popup_click_not_dispatched"

    val PRODUCED: Set<String> = linkedSetOf(
        NO_SKIP_SEMANTIC_NODE, UNSAFE_SKIP_BOUNDS, NO_AD_EVIDENCE, CLICK_NOT_ACCEPTED,
        POLL_EXHAUSTED, SKIP_DISPATCHED, CLOSE_DISPATCHED, TARGET_GONE, TARGET_STILL_VISIBLE,
        TREE_INCOMPLETE_TIME, TREE_INCOMPLETE_NODES, TREE_INCOMPLETE_TEXT, TREE_INCOMPLETE_CHILD,
        TREE_INCOMPLETE_ACCESS, CLOSE_SEMANTIC_MISMATCH, CLOSE_UNSAFE_BOUNDS,
        NO_AD_EVIDENCE_IN_WINDOW, DOWNLOAD_INDUCEMENT_NEARBY, EVIDENCE_NOT_SCOPED,
        CLOSE_TARGET_UNAVAILABLE, POPUP_SCREEN_UNAVAILABLE, POPUP_WAITING, POPUP_EXHAUSTED,
        POPUP_CLICK_NOT_DISPATCHED,
    )
    val LEGACY: Set<String> = linkedSetOf(NO_SAFE_SKIP_TARGET, NO_SAFE_CLOSE_TARGET, CLICK_DISPATCHED)
    val ALL: Set<String> = PRODUCED + LEGACY
    val SCENES: Set<String> = linkedSetOf(
        "splash", "popup", "poll-ok", "poll-end", "action", "outcome", "skip-retry-end",
        "tree-event", "tree-poll", "tree-outcome", "tree-delayed-action", "tree-deferred", "tree-node-search",
    )

    fun isAllowed(code: String): Boolean = code in ALL
}
