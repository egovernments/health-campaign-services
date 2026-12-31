# Branch Naming Convention

The branch name becomes the Docker image tag, and the deployment tool (Kargo) checks that tag.
A wrongly named branch can still **build**, but its image is **rejected at deployment**.

## Use this format

```
HCMPRE-<ticket number>-<short-description>
```

Example: `HCMPRE-4821-bank-validation-mdms`

- Start with `HCMPRE` in capital letters.
- Use the real ticket number (3 or more digits).
- Add a short description after the number, using only letters, digits and `-`.
- Do not use `/`, `_`, spaces or dots.

## Which name works where

| Branch name | Builds | Deploys to `unified-health` | PR to `develop` | PR to `master` |
|---|---|---|---|---|
| `HCMPRE-1234-description` | Yes | Yes | Yes | No |
| `master` | Yes | Yes | - | - |
| `develop` | Yes | No (tag is `develop-*`) | - | Yes |
| `hotfix/description` | Yes | No (tag is `hotfix-*`) | Yes | Yes |
| `feature/...`, `fix/...`, or no ticket number | Yes | No | Yes | No |

"Builds" means the name does not stop the build. Builds of `master` and `develop` must also pass
the Trivy security gate; other branches are not scanned.

## When to use which

| Situation | Branch to create | Where the PR goes |
|---|---|---|
| Feature, bug fix or security fix | `HCMPRE-<number>-<description>` from `develop` | `develop` |
| Testing on dev before merging | The same `HCMPRE-...` branch; build and deploy it | - |
| Release | No new branch | `develop` to `master` |
| Urgent production fix | `hotfix/<description>` from `master` | `master`, then merge `master` back into `develop` |

A `hotfix/` image cannot be deployed to `unified-health` directly. Deploy the `master` build after
the merge. To test the fix first, build the same code from an `HCMPRE-...` branch.

## How the image tag is made

The tag is the branch name, with every `/` changed to `-`, plus the short commit ID.

| Branch | Image tag | Kargo |
|---|---|---|
| `HCMPRE-4821-bank-validation-mdms` | `HCMPRE-4821-bank-validation-mdms-18023f8` | Accepted |
| `feature/bank-validation-mdms` | `feature-bank-validation-mdms-18023f8` | Rejected: lowercase prefix, no ticket number |

## Common mistakes

| Wrong | Problem | Correct |
|---|---|---|
| `feature/bank-validation-mdms` | No ticket number, uses `/` | `HCMPRE-4821-bank-validation-mdms` |
| `feature/HCMPRE-4821-bank-validation` | Tag starts with `feature-` | `HCMPRE-4821-bank-validation` |
| `hcmpre-4821-bank-validation` | Lowercase prefix | `HCMPRE-4821-bank-validation` |
| `HCMPRE_4821_bank_validation` | Uses `_` | `HCMPRE-4821-bank-validation` |
| `HCMPRE-4821` | No description | `HCMPRE-4821-bank-validation` |

## Rename a branch

```bash
git checkout <old-name>
git pull
git branch -m <old-name> HCMPRE-1234-description
git push origin -u HCMPRE-1234-description
```

Then:

1. If the old branch has an open PR, open a new PR from the new branch.
2. In GitHub Actions, run **Build — Setup** in `sync` mode so the new name appears in the build list.
   This makes an automatic commit to `master` that updates only the workflow lists.
3. Run **Build — Code**, choose the new branch and build again. Old images keep the old tag.
4. Delete the old remote branch once nobody needs it.

## Where the rules are enforced

| Check | Applies to | Rule |
|---|---|---|
| Kargo, `unified-health` project | Image tag at deployment | `master-*` or ticket branches such as `HCMPRE-1234-*` |
| Promotion guard (GitHub) | PRs into `master` | Only from `develop` or `hotfix/...` (Dependabot is exempt) |
| `branch-name-validator.yml` (GitHub) | Older branches that still have this file | `^(master\|develop\|(HCMPRE\|HCMPOST\|HCMSUB)-[0-9]{3,}-[a-zA-Z0-9-]+)$` |

**To confirm with DevOps:** the Kargo rule above comes from its rejection message, not from the live
configuration. Ask before using `HCMPOST-` or `HCMSUB-`, because only the older GitHub check is known
to accept them.

_Checked on 28 December 2026._
