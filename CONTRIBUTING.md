# Git & Contribution Guidelines

This document defines the Git workflow, branch naming, commit message format, and pull request conventions for **sailens-android**.

## 1. Branching Strategy

`main` is the canonical default branch and the published, append-only platform history. Keep it buildable. Submit changes through Pull Requests from short-lived topic branches.

### Branch Naming

Use lowercase kebab-case and a prefix that describes the kind of change:

```text
<type>/<short-description>
```

| Prefix | Usage | Example |
| --- | --- | --- |
| `feat/` | New feature or capability | `feat/guidance-start-feedback` |
| `fix/` | Bug fix | `fix/stale-camera-frames` |
| `docs/` | Documentation updates | `docs/git-conventions` |
| `refactor/` | Code restructuring without behavior change | `refactor/vision-preprocessing` |
| `perf/` | Performance improvements | `perf/semantic-score-stride` |
| `test/` | Adding or updating tests | `test/guidance-envelope` |
| `build/` | Build system or dependency changes | `build/upgrade-litert-runtime` |
| `ci/` | CI/CD and workflow changes | `ci/pr-title-check` |
| `style/` | Formatting-only changes | `style/kotlin-formatting` |
| `chore/` | Routine maintenance | `chore/update-tooling` |
| `revert/` | Reverting a previous change | `revert/guidance-regression` |

Codex-assisted work may use the special `codex/` namespace:

```text
codex/<short-description>
codex/88-stale-frames
```

`codex/` identifies the agent-assisted workflow, not the kind of change. The PR title and commit message must still describe the actual change using the Conventional Commits types below. Keep this namespace for Codex-assisted task branches; use the work-type prefixes above for ordinary topic branches.

Guidelines:

- Keep branches focused on one concern and reasonably up to date with `main`.
- Include an issue number when it helps identify the work (for example, `fix/87-obstacle-wording`).
- Delete topic branches after their PR is merged.

GitHub branch protection and rulesets are configured separately from this document. This policy does not, by itself, enable required PR reviews, required status checks, or force-push restrictions.

---

## 2. Commit Messages

This repository follows a simplified [Conventional Commits](https://www.conventionalcommits.org/) format. Scopes are optional.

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
| `style` | Formatting, whitespace, or lint-only changes with no logic impact |
| `chore` | Routine maintenance |
| `revert` | Reverts a previous commit |

### Optional Scopes

Use a short lowercase scope when a change is clearly associated with one module or repository area. The module scopes are short aliases for the actual Gradle project paths:

| Scope | Gradle project |
| --- | --- |
| `app` | `:app` |
| `camera` | `:sailens-camera` |
| `core` | `:sailens-core` |
| `describe` | `:sailens-describe` |
| `guidance` | `:sailens-guidance` |
| `output` | `:sailens-output` |
| `runtime` | `:sailens-runtime` |
| `shell` | `:sailens-shell` |
| `vision` | `:sailens-vision` |
| `vlm` | `:sailens-vlm` |

Other established scopes:

| Scope | Usage |
| --- | --- |
| `docs` | Documentation under `docs/` or repository-level documentation |
| `ci` | GitHub Actions and CI configuration |
| `scripts` | Repository scripts |
| `deps` | Dependency updates spanning modules or areas |

Use the scope that best identifies the primary area changed. If a change spans multiple modules, omit the scope rather than inventing a combined one. When a new stable module or repository area is introduced, update this table if it needs its own scope.

### Style Rules

- Use the imperative form in the description (for example, `add`, `fix`, `guard`, or `optimize`, not `added` or `fixing`).
- Keep the header concise (aim for 72 characters or fewer) and do not end it with a period.
- Use the optional body to explain why the change was made when the context is not obvious.
- For breaking changes, append `!` after the type or scope (for example, `feat(runtime)!: change model input contract`) or include a `BREAKING CHANGE:` footer.

### Examples

```text
feat: guard against starting guidance without alert output
fix(guidance): hold prompts when camera frames are stale
perf(vision): read semantic scores by channel stride
docs: add Git conventions and PR template
build(deps): upgrade Android LiteRT runtime
feat(runtime)!: change model input contract
```

Avoid vague or unformatted messages such as `update`, `fix bug`, or `WIP`.

---

## 3. Pull Requests & Merge Workflow

1. **PR Title**: Use the same Conventional Commits format: `<type>[optional scope][!]: <description>`. The `.github/workflows/pr-title.yml` workflow validates the title when a PR is opened, edited, updated with new commits, or reopened.
2. **PR Description**: Fill out `.github/PULL_REQUEST_TEMPLATE.md`, summarize the motivation and changes, and link related issues using `Closes #<number>` or `Refs #<number>` when applicable.
3. **CI Checks**: Ensure all required checks pass before merging.
4. **Merge Strategy**: Use **Squash and merge** for topic PRs so each PR contributes one semantic commit to `main`. The final squash commit title must match the PR title and follow Conventional Commits. Avoid merge commits and rebase merges for the normal PR workflow. GitHub repository settings should allow only Squash and merge if this policy is to be enforced by GitHub.
5. **After Merge**: Delete the topic branch once the PR is merged.

---

## 4. Git History Hygiene

`main` is append-only because downstream consumers may pin an exact platform commit.

- Never force-push to `main`.
- Never reset, amend, rebase, or squash commits that have already been published on `main`.
- Squashing an unmerged topic branch into a new commit on `main` is expected and does not rewrite existing `main` history.
- Rebasing or force-pushing your own unmerged topic branch is acceptable when needed.
- Correct mistakes on `main` with a new corrective or revert commit; do not rewrite published history.

These rules protect reproducible downstream builds and existing clones. They are consistent with the repository's distribution model: the official app pins Sailens Android by an exact commit SHA.

---

## 5. Platform Version Identity

`sailens-android` is the reusable platform repository, not the official end-user product distribution.

- The exact Sailens Android commit SHA is the platform version boundary consumed by downstream repositories.
- The official product repository, `wnbotoo/sailens-app`, owns product release versions, release tags, and release manifests.
- Do not use a Sailens Android tag as a substitute for the exact platform commit pinned by a product build.
- If the platform later needs its own formal release-tag scheme, define that policy separately. Do not infer platform release versions from the product's version numbers.

See [`docs/distribution-model.md`](docs/distribution-model.md) for the repository and distribution contract.
