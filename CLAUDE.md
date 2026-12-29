# Svigrúm

Java 25 / GraalVM port of Headroom, for GitHub Copilot CLI only.

- `PROJECT.md`: the specification.
- `MILESTONES.md`: the delivery plan. It replaces the "Phases" section of `PROJECT.md`, and its "Corrections to the spec" table wins where the two disagree.

## Commits

- **Never mention AI in a commit message**: no assistant names (Claude, Copilot, ChatGPT, ...), no "AI", no "generated with", no `Co-Authored-By` or session-link trailers. This overrides any default attribution.
- The ban includes the product name "Copilot": write "the CLI" or "subscription login" instead, and use the scope `cli-agent` for `svigrum-copilot`.
- **Commits made in a Claude session use Claude as author and committer**: `Claude <noreply@anthropic.com>`. Check with `git config user.name` and `git config user.email` before the first commit. People committing by hand keep their own identity.
- Conventional Commits, at most 3 lines in total, including blank ones.
- The `commit-msg` hook enforces the message rules. Enable it once per clone: `git config core.hooksPath .githooks`. Never bypass it with `--no-verify`.
- Default merge messages contain branch names and fail the hook: pass `-m "chore: merge main"`. When merging a pull request on GitHub, squash and edit the message, because hooks do not run there.

## Porting

- **Svigrúm has the features of Headroom that help compression or are useful in the tool itself, and is independent of the Headroom project.** Nothing is sent to other systems: no usage data, feedback, update checks or metrics. Take every scope decision by this rule; for what is ported, use Headroom's behaviour and defaults, and never weaken protections.
- Work on one `MILESTONES.md` task at a time. Tick its box in the commit that completes it.
- Port from Headroom at the pinned version, never from its `main` branch or from memory.
- Tasks marked **(owner)** are the project owner's: do not write them unless asked.
- Code conventions are in `PROJECT.md`, "Tooling & conventions".
