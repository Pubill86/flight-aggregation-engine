# PreToolUse hook for Bash and PowerShell: asks the user before any operation that
# CLAUDE.md "Restricted operations" lists (database and Redis writes, Git branch,
# commit and history changes, GitHub writes, deployments). Read-only commands pass.
# Returns "ask" rather than "deny" so the user approves each operation in the
# permission dialog; approval covers that single call only.

$ErrorActionPreference = 'Stop'
[Console]::InputEncoding = [Text.Encoding]::UTF8

$payload = [Console]::In.ReadToEnd() | ConvertFrom-Json
$command = [string]$payload.tool_input.command
if ([string]::IsNullOrWhiteSpace($command)) { exit 0 }

$opts = [Text.RegularExpressions.RegexOptions]::IgnoreCase -bor [Text.RegularExpressions.RegexOptions]::Singleline
# Global options such as "git -C dir" or "git -c key=value" may precede the subcommand.
$git = '\bgit(?:\s+-[Cc]\s+\S+)*\s+'

$rules = @(
    @{ Reason = 'Git commit or history change (commit, amend, merge, rebase, reset, cherry-pick, revert, pull)'
       Pattern = $git + '(?:commit|merge|rebase|reset|cherry-pick|revert|pull|am)\b' },
    @{ Reason = 'Git push or remote change'
       Pattern = $git + '(?:push\b|remote\s+(?:add|remove|rm|rename|set-url)\b)' },
    @{ Reason = 'Git branch creation, switch, rename or deletion'
       Pattern = $git + '(?:switch\b|checkout(?!\s+--\s)\b|branch\s+(?:-[dDmMcCuf]\b|--(?:delete|move|copy|set-upstream-to|unset-upstream|force)\b|[^-\s])|worktree\s+(?:add|remove|move)\b)' },
    @{ Reason = 'Git tag or stash removal'
       Pattern = $git + '(?:tag\s+[^-\s]|tag\s+-[ad]\b|stash\s+(?:drop|clear)\b)' },
    @{ Reason = 'GitHub repository write (pull request, issue, release, repository, workflow)'
       Pattern = '\bgh\s+(?:pr\s+(?:create|merge|close|reopen|edit|ready|comment|review)|issue\s+(?:create|close|reopen|edit|comment|delete)|release\s+(?:create|delete|edit|upload)|repo\s+(?:create|edit|delete|rename|archive|sync|fork)|workflow\s+(?:run|enable|disable)|run\s+(?:rerun|cancel|delete)|secret\s+(?:set|delete)|variable\s+(?:set|delete))\b' },
    @{ Reason = 'GitHub API write call'
       Pattern = '\bgh\s+api\b.*(?:(?:-X|--method)\s*(?:POST|PUT|PATCH|DELETE)|\s(?:-f|-F|--field|--raw-field|--input)\s)' },
    @{ Reason = 'PostgreSQL write, DDL or script execution'
       Pattern = '\b(?:psql|pgcli)\b.*(?:\b(?:INSERT|UPDATE|DELETE|DROP|ALTER|CREATE|TRUNCATE|GRANT|REVOKE|COPY|VACUUM|REINDEX)\b|\s-f\s|\.sql\b|<)' },
    @{ Reason = 'Database creation, drop or restore'
       Pattern = '\b(?:createdb|dropdb|pg_restore)\b' },
    @{ Reason = 'Flyway migration or schema change'
       Pattern = '\bflyway\b.*\b(?:migrate|clean|repair|baseline|undo)\b|flyway:(?:migrate|clean|repair|baseline|undo)' },
    @{ Reason = 'Redis write or configuration change'
       Pattern = '\bredis-cli\b.*(?:\b(?:SET|SETEX|SETNX|PSETEX|MSET|MSETNX|GETSET|GETDEL|GETEX|DEL|UNLINK|FLUSHDB|FLUSHALL|EXPIRE|PEXPIRE|EXPIREAT|PEXPIREAT|PERSIST|RENAME|RENAMENX|COPY|MOVE|RESTORE|APPEND|INCR|INCRBY|INCRBYFLOAT|DECR|DECRBY|HSET|HSETNX|HMSET|HDEL|HINCRBY|LPUSH|RPUSH|LPOP|RPOP|LSET|LREM|LTRIM|SADD|SREM|SPOP|SMOVE|ZADD|ZREM|ZINCRBY|ZPOPMIN|ZPOPMAX|XADD|XDEL|XTRIM|XGROUP|PUBLISH|EVAL|EVALSHA|FCALL|SCRIPT|FUNCTION|SHUTDOWN|SAVE|BGSAVE|BGREWRITEAOF|REPLICAOF|SLAVEOF|DEBUG|MIGRATE)\b|\bCONFIG\s+(?:SET|REWRITE|RESETSTAT)\b|--pipe\b)' },
    @{ Reason = 'Removal of database or Redis volumes'
       Pattern = '\bdocker(?:-compose|\s+compose)\b.*\bdown\b.*(?:\s-v\b|--volumes\b)|\bdocker\s+volume\s+(?:rm|prune)\b|\bdocker\s+system\s+prune\b.*--volumes\b' },
    @{ Reason = 'Deployment or release'
       Pattern = '\b(?:kubectl\s+(?:apply|create|delete|replace|patch|rollout|scale)|helm\s+(?:install|upgrade|uninstall|rollback)|docker\s+push|mvn\b.*\b(?:deploy|release:\w+))\b' }
)

$matched = @($rules | Where-Object { [regex]::IsMatch($command, $_.Pattern, $opts) } | ForEach-Object { $_.Reason })
if ($matched.Count -eq 0) { exit 0 }

$reason = 'Restricted operation (CLAUDE.md, decision-checkpoint skill): ' + ($matched -join '; ') +
          '. Approve only if you asked for this exact operation.'
@{
    hookSpecificOutput = @{
        hookEventName            = 'PreToolUse'
        permissionDecision       = 'ask'
        permissionDecisionReason = $reason
    }
} | ConvertTo-Json -Compress -Depth 4
exit 0
