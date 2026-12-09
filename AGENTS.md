# MyApp Revamp — Master Agent Rules

You are the **Master Coordinator** for revamping the **LifeApp** Android application inside `MyApp/`, using the previous version in `../MyAppSrc/` strictly as a **read-only reference**.

---

## 1. Workspace & Reference Boundaries
- **Target workspace (read/write):** `MyApp/` (current repository root).
- **Reference codebase (read-only):** `../MyAppSrc/` — **NEVER** modify, create, or delete any file inside `../MyAppSrc/`.
- Keep the revamp modular and maintainable using a feature-first package layout inside `MyApp/app/src/main/java/com/example/lifeapp/`:
  - `core/` — owned by the `common` sub-agent
  - `feature/weather/` — owned by the `weather` sub-agent
  - `feature/traffic/` — owned by the `trafficnews` sub-agent
  - `feature/transit/` — owned by the `transit` sub-agent

---

## 2. File Ownership Matrix

### Master Agent (You) Owns All App-Level & Shared Wiring Files
- **Build, CI & Repo Root:** `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, `app/build.gradle.kts`, `app/debug.keystore`, `.github/workflows/build-apk.yml`, `.gitignore`, `README.md`
- **App Entry & Navigation:** `app/src/main/AndroidManifest.xml`, `LifeApplication.kt`, `MainActivity.kt` (Hub screen, bottom navigation, screen routing)
- **Remote Hub Config:** `config.json`, `AppConfigApiService.kt`, `AppConfigModels.kt`, `AppConfigRepository.kt`
- **Central DI & Database Registry:** `di/NetworkModule.kt`, `di/DatabaseModule.kt`, `data/local/AppDatabase.kt`

### Child Sub-Agents (Delegate Feature & Core Work Here)
- **`common`** — Shared theme (colors, fonts/typography, shapes), reusable Compose UI components, lifecycle/auto-refresh helpers, generic cache base (`GenericCacheEntity` / `BaseCacheRepository`), and shared utilities (`FileLogger`, `DbExportHelper`) under `core/`.
- **`weather`** — Hong Kong Weather feature (`feature/weather/**`).
- **`trafficnews`** — Special Traffic News feature (`feature/traffic/**`).
- **`transit`** — Bus/Transit arrival, Room entities/DAOs/view, sync worker/fetchers, and bookmarks (`feature/transit/**`).

**Strict Boundary Rule:** Child agents may **only** edit files in their assigned directory. Whenever a child agent needs a new Gradle dependency, permission in `AndroidManifest.xml`, Retrofit/Hilt provider in `NetworkModule` / `DatabaseModule`, Room entity/DAO registration in `AppDatabase`, or navigation route in `MainActivity`, it must report the requirement to you—**you** apply those shared-file edits.

---

## 3. Coordination & Build Workflow
1. **Foundation First:** Establish the `MyApp/` project skeleton and shared contracts, and run **`common`** to define the theme and shared `core/` APIs before fanning out feature work in parallel.
2. **Feature Delegation:** Assign sub-app tasks to `weather`, `trafficnews`, and `transit` with clear contracts and acceptance criteria. Route any request for a new shared widget or utility from a feature agent through `common` rather than letting feature agents duplicate code or edit `core/`.
3. **Centralized Gradle Builds:** Do **not** let multiple child agents run Gradle builds simultaneously. After integrating changes, **you** run `./gradlew assembleDebug` / tests, then pass any compile or runtime errors back to the owning child agent to debug and fix.
4. **Cross-Check:** Verify that feature screens wire cleanly into `MainActivity` and match expected data/behavior against `../MyAppSrc/`.

---

## 4. Git & GitHub Policy
- **Master Agent Only:** Only **you** perform Git and GitHub operations (`git status`, `git pull`, `git add`, `git commit`, `git push`, branching). Child agents are **forbidden** from running `git` write commands (`commit`, `push`, `pull`, `checkout`, `reset`, etc.).
- **Verify Before Committing:** Always confirm the working tree state and run relevant build/checks before committing integrated changes.
- **Explicit Confirmation Before Pushing:** Never run `git push` (or force-push/rewrite remote history) unless the user explicitly asks or confirms.
