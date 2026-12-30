package com.unoone.agent.safety

/**
 * The single finance-app detector (moved out of AppManagerScreen, Round 1 2026-11-16, so
 * notification capture can apply the same pin the App Manager shows). Detection is
 * intentionally name/package based and conservative: a hit pins the app to Read and
 * disables write. False "read-only" on a benign app is a small cost; a drivable bank app
 * would be a real one. The hint list is byte-for-byte the previous AppManagerScreen list.
 */
object FinanceApps {
    val HINTS: List<String> = listOf(
        "bank", "sbi", "hdfc", "icici", "axis", "kotak", "pnb", "idbi", "yesbank",
        "paytm", "phonepe", "paisa", "bharatpe", "cred", "upi", "money", "wallet",
        "insur", "finance", "mobikwik", "freecharge", "jupiter", "famapp",
        "capital", "loan", "credit", "mutual", "invest", "birla", "groww", "zerodha", "kite"
    )

    fun isFinancial(pkg: String, label: String = ""): Boolean {
        val hay = (pkg + " " + label).lowercase()
        return HINTS.any { hay.contains(it) }
    }
}
