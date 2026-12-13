package com.jingshu.adguard.engine

import com.jingshu.adguard.data.DiagnosticReasons

/** A failed existing safety gate; these reasons never authorize a click. */
internal enum class PopupCloseRejection(val reasonCode: String?) {
    NO_CLOSE_SEMANTIC(null),
    TARGET_UNAVAILABLE(DiagnosticReasons.CLOSE_TARGET_UNAVAILABLE),
    SCREEN_UNAVAILABLE(DiagnosticReasons.POPUP_SCREEN_UNAVAILABLE),
    SEMANTIC_MISMATCH(DiagnosticReasons.CLOSE_SEMANTIC_MISMATCH),
    UNSAFE_BOUNDS(DiagnosticReasons.CLOSE_UNSAFE_BOUNDS),
    NO_AD_EVIDENCE(DiagnosticReasons.NO_AD_EVIDENCE_IN_WINDOW),
    DOWNLOAD_NEARBY(DiagnosticReasons.DOWNLOAD_INDUCEMENT_NEARBY),
    EVIDENCE_NOT_SCOPED(DiagnosticReasons.EVIDENCE_NOT_SCOPED)
}
