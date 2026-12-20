package com.adbguard.app.data.root

/**
 * Isolates the internal adbd TCP port using dedicated iptables / ip6tables chains:
 *  - ADB_GUARD_IN:  Drops all non-loopback ingress traffic to internalPort (IPv4 + IPv6).
 *  - ADB_GUARD_OUT: Optionally restricts loopback egress to internalPort to this app's UID only.
 */
object FirewallController {

    private const val CHAIN_IN = "ADB_GUARD_IN"
    private const val CHAIN_OUT = "ADB_GUARD_OUT"

    data class FirewallApplyResult(
        val ingressBlocked: Boolean,
        val uidIsolated: Boolean,
        val warning: String? = null
    )

    suspend fun applyRules(
        internalPort: Int,
        appUid: Int,
        enforceUidIsolation: Boolean
    ): Result<FirewallApplyResult> {
        require(internalPort in 1024..65535) { "Invalid internal port: $internalPort" }
        require(appUid >= 0) { "Invalid owner UID: $appUid" }

        // Ensure clean state first
        clearRules()

        val ingressScript = buildString {
            appendLine("set -e")
            appendLine("IPT='iptables -w 5'")
            appendLine("iptables -w 5 -L >/dev/null 2>&1 || IPT='iptables'")
            appendLine("\$IPT -N $CHAIN_IN 2>/dev/null || true")
            appendLine("\$IPT -F $CHAIN_IN")
            appendLine("\$IPT -A $CHAIN_IN ! -i lo -p tcp --dport $internalPort -j DROP")
            appendLine("\$IPT -I INPUT 1 -j $CHAIN_IN")

            appendLine("if command -v ip6tables >/dev/null 2>&1; then")
            appendLine("  IP6T='ip6tables -w 5'")
            appendLine("  ip6tables -w 5 -L >/dev/null 2>&1 || IP6T='ip6tables'")
            appendLine("  \$IP6T -N $CHAIN_IN 2>/dev/null || true")
            appendLine("  \$IP6T -F $CHAIN_IN")
            appendLine("  \$IP6T -A $CHAIN_IN ! -i lo -p tcp --dport $internalPort -j DROP")
            appendLine("  \$IP6T -I INPUT 1 -j $CHAIN_IN")
            appendLine("fi")
        }

        val ingressRes = RootShellExecutor.exec(ingressScript)
        if (!ingressRes.isSuccess) {
            clearRules()
            return Result.failure(
                IllegalStateException("配置入站防火墙失败: ${ingressRes.stderr.ifBlank { "exit ${ingressRes.code}" }}")
            )
        }

        if (!enforceUidIsolation) {
            return Result.success(FirewallApplyResult(ingressBlocked = true, uidIsolated = false))
        }

        // Optional UID isolation (best-effort in case kernel lacks xt_owner)
        val uidScript = buildString {
            appendLine("set -e")
            appendLine("IPT='iptables -w 5'")
            appendLine("iptables -w 5 -L >/dev/null 2>&1 || IPT='iptables'")
            appendLine("\$IPT -N $CHAIN_OUT 2>/dev/null || true")
            appendLine("\$IPT -F $CHAIN_OUT")
            appendLine("\$IPT -A $CHAIN_OUT -o lo -p tcp --dport $internalPort -m owner ! --uid-owner $appUid -j REJECT")
            appendLine("\$IPT -I OUTPUT 1 -j $CHAIN_OUT")

            appendLine("if command -v ip6tables >/dev/null 2>&1; then")
            appendLine("  IP6T='ip6tables -w 5'")
            appendLine("  ip6tables -w 5 -L >/dev/null 2>&1 || IP6T='ip6tables'")
            appendLine("  \$IP6T -N $CHAIN_OUT 2>/dev/null || true")
            appendLine("  \$IP6T -F $CHAIN_OUT")
            appendLine("  \$IP6T -A $CHAIN_OUT -o lo -p tcp --dport $internalPort -m owner ! --uid-owner $appUid -j REJECT")
            appendLine("  \$IP6T -I OUTPUT 1 -j $CHAIN_OUT")
            appendLine("fi")
        }

        val uidRes = RootShellExecutor.exec(uidScript)
        return if (uidRes.isSuccess) {
            Result.success(FirewallApplyResult(ingressBlocked = true, uidIsolated = true))
        } else {
            // Clean partial output chain without disturbing ingress protection
            clearOutputChainOnly()
            Result.success(
                FirewallApplyResult(
                    ingressBlocked = true,
                    uidIsolated = false,
                    warning = "当前内核不支持 UID 隔离规则，已保留外部入站拦截"
                )
            )
        }
    }

    suspend fun clearRules() {
        val script = buildString {
            appendLine("for bin in iptables ip6tables; do")
            appendLine("  command -v \$bin >/dev/null 2>&1 || continue")
            appendLine("  CMD=\"\$bin -w 5\"")
            appendLine("  \$bin -w 5 -L >/dev/null 2>&1 || CMD=\"\$bin\"")
            appendLine("  while \$CMD -D INPUT -j $CHAIN_IN 2>/dev/null; do :; done")
            appendLine("  \$CMD -F $CHAIN_IN 2>/dev/null || true")
            appendLine("  \$CMD -X $CHAIN_IN 2>/dev/null || true")
            appendLine("  while \$CMD -D OUTPUT -j $CHAIN_OUT 2>/dev/null; do :; done")
            appendLine("  \$CMD -F $CHAIN_OUT 2>/dev/null || true")
            appendLine("  \$CMD -X $CHAIN_OUT 2>/dev/null || true")
            appendLine("done")
        }
        RootShellExecutor.exec(script)
    }

    private suspend fun clearOutputChainOnly() {
        val script = buildString {
            appendLine("for bin in iptables ip6tables; do")
            appendLine("  command -v \$bin >/dev/null 2>&1 || continue")
            appendLine("  CMD=\"\$bin -w 5\"")
            appendLine("  \$bin -w 5 -L >/dev/null 2>&1 || CMD=\"\$bin\"")
            appendLine("  while \$CMD -D OUTPUT -j $CHAIN_OUT 2>/dev/null; do :; done")
            appendLine("  \$CMD -F $CHAIN_OUT 2>/dev/null || true")
            appendLine("  \$CMD -X $CHAIN_OUT 2>/dev/null || true")
            appendLine("done")
        }
        RootShellExecutor.exec(script)
    }
}
