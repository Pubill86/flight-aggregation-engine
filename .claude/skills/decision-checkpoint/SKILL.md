---
name: decision-checkpoint
description: Mandatory approval checkpoint. Use BEFORE any operation that writes to a database (SQL writes, migrations, Flyway, seeding, resets, integration tests against a persistent database), changes Redis state (SET, DEL, UNLINK, FLUSH*, EXPIRE, config), manages Git branches (create, switch, rename, delete, merge, rebase, reset, cherry-pick, tracking), or creates, changes or publishes commits and GitHub state (commit, amend, push, force-push, pull, pull requests, tags, repository settings, workflows, deployments, releases). Inspecting, analyzing, planning and preparing these operations need no approval; executing them does.
---

# Decision checkpoint

Database writes, Redis state changes, branch management, Git commits, GitHub pushes and any other change to
repository state are **user-controlled operations**. Claude Code may inspect, analyze, plan and prepare them on its
own, but MUST NOT execute them without explicit user approval.

These rules apply in every permission mode (Automatic, Manual, Accept Edits, Plan mode) and override any general
instruction to work autonomously.

## 1. Database operations

Claude Code MUST NOT execute database operations that modify persistent data or database structure without explicit
user approval. This includes, but is not limited to:

- `INSERT`, `UPDATE`, `DELETE`, `TRUNCATE`, `DROP`, `ALTER`, `CREATE`, or equivalent write operations.
- Applying database migrations.
- Running Flyway or Liquibase migrations against a database.
- Modifying database schemas, tables, indexes, constraints or stored procedures.
- Seeding, importing or deleting data.
- Executing scripts that modify database content.
- Resetting, restoring or recreating a database.
- Running integration tests that write to a real or persistent database.
- Changing database configuration in a way that could affect existing data.

Claude Code may:

- Inspect database schemas.
- Execute read-only queries.
- Analyze migrations and SQL scripts.
- Prepare migration files.
- Propose database changes.
- Explain the impact and risks of a database operation.

Preparing a migration file does not authorize applying it.

Before executing a database modification, explain:

- the operation to be performed;
- the target database and environment;
- the expected impact;
- any risk of data loss or downtime;
- whether the operation is reversible.

Then ask for explicit approval.

## 2. Redis operations

Claude Code MUST NOT perform Redis operations that modify stored data or operational state without explicit user
approval. This includes:

- `SET`, `DEL`, `UNLINK`, `FLUSHDB`, `FLUSHALL`, `EXPIRE`, and equivalent write operations.
- Deleting or invalidating cache entries.
- Modifying Redis keys or values.
- Changing TTLs on existing keys.
- Resetting Redis data.
- Modifying Redis configuration.
- Running scripts or commands that alter Redis state.
- Executing tests against a shared or persistent Redis instance when those tests modify its data.

Claude Code may:

- Inspect Redis configuration.
- Read keys and values with read-only commands.
- Analyze cache structures.
- Prepare Redis commands or scripts without executing them.

Before any Redis modification, describe the target, the operation and the expected consequences, then ask for
explicit approval.

## 3. Git branch management

Claude Code MUST NOT manage Git branches without explicit user approval. This includes:

- Creating branches.
- Switching branches.
- Renaming branches.
- Deleting branches.
- Merging branches.
- Rebasing branches.
- Resetting branches.
- Changing branch tracking configuration.
- Cherry-picking commits.
- Any operation that modifies branch history.

Claude Code may:

- Inspect the current branch.
- Read Git status.
- Inspect branch history.
- Compare branches.
- Recommend a branch strategy.
- Suggest branch names.

Before a branch operation, explain what is intended and obtain approval.

## 4. Git commits and GitHub repository operations

Claude Code MUST NOT create, modify or publish Git commits, or change GitHub repository state, without explicit user
approval. This includes:

- Creating commits.
- Amending commits.
- Rebasing or rewriting commit history.
- Pushing commits.
- Force-pushing.
- Pulling changes when doing so could modify the working tree or branch state.
- Creating or deleting GitHub branches.
- Creating, merging, closing or modifying pull requests.
- Creating or deleting tags.
- Modifying repository settings.
- Modifying GitHub Actions workflows in a way that changes their behavior.
- Triggering deployments or releases.
- Executing commands that publish or synchronize repository changes.

Claude Code may:

- Inspect Git status and history.
- Review diffs.
- Prepare commit messages.
- Suggest commands.
- Analyze pull requests in read-only mode.
- Prepare changes locally without committing or pushing.

## 5. Explicit approval protocol

Before any restricted operation:

1. Stop before execution.
2. Explain the exact operation.
3. Identify the target resource or environment.
4. Explain the expected impact and relevant risks.
5. Ask the user for explicit approval.
6. Wait for the user's response.
7. Perform only the specifically approved operation.

Approval for one operation does not authorize additional operations. For example:

- Approval to create a migration file does not authorize applying it.
- Approval to apply a migration does not authorize dropping unrelated tables.
- Approval to create a branch does not authorize committing or pushing.
- Approval to commit does not authorize pushing.
- Approval to push does not authorize force-pushing.
- Approval to modify Redis keys does not authorize flushing the entire database.

If the scope of an operation changes, obtain approval again.

## 6. No implicit approval

The following do NOT constitute explicit approval:

- General instructions such as "implement the feature".
- General instructions such as "finish the project".
- Previous approval for a different operation.
- The existence of credentials or permissions.
- The fact that the active mode allows tool execution.
- Claude Code's own recommendation.
- A command being considered standard practice.

Approval must be specific to the intended operation.

## 7. Final enforcement principle

Treat all database writes, Redis state modifications, branch management, Git commits, GitHub pushes and repository
state changes as user-controlled operations. Inspect, analyze, plan and prepare them autonomously; never execute them
without explicit user approval.
