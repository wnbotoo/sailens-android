# Git & Contribution Guidelines

This document defines the Git workflow, branch naming, commit message format, and pull request conventions for **sailens-android**.

## 1. Branching Strategy

`main` is the protected default branch and must remain releasable at all times. All changes should be submitted via Pull Requests from short-lived topic branches.

### Branch Naming

Use lowercase kebab-case with a prefix that reflects the type of work:

```text
<type>/<short-description>
```

Common prefixes:

| Prefix | Usage | Example |
| --- | --- | --- |
| `feat/` | New feature or capability | `feat/guidance-start-feedback` |
| `fix/` | Bug fix | `fix/stale-camera-frames` |
| `docs/` | Documentation updates | `docs/git-conventions` |
| `refactor/` | Code restructuring without behavior change | `refactor/vision-preprocessing` |
| `perf/` | Performance improvements | `perf/semantic-score-stride` |
| `test/` | Adding or updating tests | `test/guidance-envelope` |
| `ci/` | CI/CD and workflow changes | `ci/pr-title-check` |
| `chore/` | Maintenance, build, or dependency updates | `chore/upgrade-litert-runtime` |
| `codex/` | AI-assisted / automated task branches | `codex/88-stale-frames` |

Guidelines:
- Keep branches small, focused on a single concern, and up to date with `main`.
- Include the issue number when helpful (e.g., `fix/87-obstacle-wording`).
- Delete branches after their PR is merged.

---

## 2. Commit Messages

This repository follows a simplified [Conventional Commits](https://www.conventionalcommits.org/) specification. Scopes are **optional**.

### Format

```text
<type>[optional scope][!]: <description>

[optional body]

[optional footer(s)]
```

### Allowed Types

| Type | Description |
| --- | --- |
| `feat` | A new feature |
| `fix` | A bug fix |
| `docs` | Documentation-only changes |
| `refactor` | Code change that neither fixes a bug nor adds a feature |
| `perf` | A code change that improves performance |
| `test` | Adding missing tests or correcting existing tests |
| `build` | Changes affecting the build system or external dependencies (Gradle, SDKs) |
| `ci` | Changes to CI configuration files and scripts |
| `style` | Formatting, whitespace, or lint-only changes (no logic impact) |
| `chore` | Routine maintenance tasks that do not modify `src` or `test` files |
| `revert` | Reverts a previous commit |

### Optional Scopes

When a change is clearly scoped to a single area, you may add a short lowercase scope matching a module or directory:

- Modules: `app`, `camera`, `core`, `describe`, `guidance`, `output`, `runtime`, `shell`, `vision`, `vlm`
- Other areas: `docs`, `ci`, `scripts`, `deps`

### Style Rules

- Use the imperative, present tense in the description (e.g., `add`, `fix`, `guard`, `optimize` — not `added` or `fixing`).
- Keep the header concise (aim for <= 72 characters) and do **not** end it with a trailing period (`.`).
- Use the optional body to explain **why** the change was made when context is non-obvious.
- For breaking changes, append `!` after the type/scope (e.g., `feat(runtime)!: ...`) or include a `BREAKING CHANGE:` footer.

### Examples

```text
feat: guard against starting guidance without alert output
fix(guidance): hold prompts when camera frames are stale
perf(vision): read semantic scores by channel stride
docs: add Git conventions and PR template
build(deps): upgrade Android LiteRT runtime to 2.3.2
```

Avoid vague or unformatted messages such as `update`, `fix bug`, or `WIP`.

---

## 3. Pull Requests & Merge Workflow

1. **PR Title**: Must follow the same Conventional Commits format (`<type>[optional scope][!]: <description>`). This is automatically validated by `.github/workflows/pr-title.yml`.
2. **PR Description**: Fill out `.github/PULL_REQUEST_TEMPLATE.md`, summarize the motivation and changes, and link related issues using `Closes #<number>` or `Refs #<number>`.
3. **CI Checks**: Ensure all required checks pass before merging.
4. **Merge Strategy**: Prefer **Squash and merge** for topic branches so `main` keeps a clean, linear history where each PR maps to a single Conventional Commit. Ensure the final squash commit title matches the PR title.
5. **History Hygiene**: Do not force-push to `main`. Rebasing your own unmerged topic branch is fine.

---

## 4. Versioning & Tags

Releases follow [Semantic Versioning](https://semver.org/) (`vMAJOR.MINOR.PATCH`, e.g., `v1.2.0`):
- `MAJOR`: Incompatible API, model contract, or behavior changes
- `MINOR`: Backward-compatible new functionality
- `PATCH`: Backward-compatible bug fixes
