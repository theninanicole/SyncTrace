# Validation Metrics

SyncTrace records the measurable outcomes from the Software Project Proposal (M1–M8) automatically, for every team, from the moment it's deployed. The results are for SyncTrace developers only: a developer opens **`/synctrace/metrics`** (not linked in the sidebar) to see each team's results against its targets, and exports everything in one click. Developers are the accounts listed in `SYNCTRACE_DEVELOPER_EMAILS` (`synctrace.developer-emails`, comma-separated login emails); teachers and students get 403 from every metrics read endpoint.

Recording is always on. Nothing has to be started before a validation session.

---

## Measurable SMART Goal targets (T1–T7)

The Metrics page, the metric exports and the audit report's **Measurable Targets** section show the targets below. T1 and T3–T7 are built from the recorded data described in the rest of this document. T2 is read from each team's coverage versions: a snapshot of the saved traceability matrix after every Analyze run. M4 (mapping stage time) and M6 (analysis run time) are no longer measured.

| Code | Target | Value | Source |
|---|---|---|---|
| T1 | Each retrieval, extraction or preprocessing run ≤ 5 min | latest, average and max run; runs over the limit | M1 + M2 (per document) + M3 (per repository) events |
| T2 | SMART Goal coverage ≥ 90 % after user correction | **Average of the scored teams' v2 coverage** (not pooled cells). **v1** = the matrix at the team's first team-wide Analyze run (`validation_goal_coverage_versions`, version 1). **v2** = the team's **newest Analyze run whose links differ from v1's** (`mapping_hash`: goals, stages and component ids; edited text alone is not a change). A team corrects its mapping and runs AI Analysis again, and that run becomes v2; each later run with changed links replaces it. A rerun with v1's links is not a correction and doesn't count. A team's v2 coverage counts **each objective in each stage**: Σ (objectives covered in each stage started in v2) ÷ (objectives × stages started in v2) × 100 %. A goal's objectives are its Specific objectives, or the General goal when it has none, so a goal with gaps left still earns the transactions it covers. A stage is started when any goal maps a component to it. An objective is covered in a stage when the goal has **every component that stage needs** (SRS: use case diagram, activity diagram, wireframe; SDD: UI design, class diagram, sequence diagram, ERD/data design; other stages: any component) **and no open (not dismissed) AI gap** of the latest analysis in that stage names the objective (`objective:<id>` in its components). An objective with no use case at all in the SRS is uncovered in every stage; REVIEW_INCOMPLETE makes every objective of the goal uncovered. Gaps that name no objective (unrelated component, contradiction, broken continuity) fail the goal's status but don't count against coverage. `covered_cells`/`total_cells` hold these objective-stage pair counts (versions saved before 2026-12-05 hold goal-stage pairs). The open findings are those of that Analyze run. Team states: **scored** (has v2), **pending correction** (v1, no v2), **not started** (no v1; teams with SMART goals). Met when the average ≥ 90 %; **Not yet measurable** while fewer than `targets.min-scored-teams` (3, shared with T6) teams are scored. Teams met (v2 ≥ 90 %) is information only. The v1 → v2 line compares v1's stages only (v2's covered objective-stage pairs in v1's stages ÷ (v2's objectives × v1's stages), stored with each version as `covered_cells_on_v1_stages`; versions saved before it was stored show no comparison); it doesn't decide the result. The fully covered, partial and unmapped goal counts are still stored and exported for detail. The Results page, the Overview team cards and the audit report's Alignment use the same formula on live data, scored only from an analysis of the current mapping (otherwise "—") | `validation_goal_coverage_versions` (v1 and v2); all time, not limited by the date range |
| T3 | ≥ 70 % of reviewed AI-suggested links accepted or edited | (accepted + edited) ÷ (accepted + edited + rejected) | `mapping_suggestions` (same rule as M5) |
| T4 | Gap-detection precision ≥ 85 % | confirmed ÷ (confirmed + dismissed) | `continuity_finding_reviews` |
| T5 | 100 % of detected gaps have an explanation and a recommendation | gaps with both ÷ gaps, over runs that found a gap; latest run shown | `validation_analysis_coverage` (M7) |
| T6 | Teacher monitoring and review of a group ≤ 10 min | latest, average and longest **review** (active time); reviews over 10 min; Met when the **average** review ≤ 10 min | `validation_review_sessions` (tagged `page = team_results`); Overview time from `validation_overview_sessions` |
| T7 | Audit report export ≤ 10 s | latest, average and max export, per format | M8 events |

**Met / Not met / No data.** A time target is met when every run succeeded within its limit (`required-pct-within-target`, 100 % by default). A percentage target is met when it reaches the target. With nothing recorded, the result is "No data".

**T4 precision (REQ-309).**
- Teachers and students can mark each finding *Confirmed* or *Dismissed*, with an optional reason for a dismissal, in the Issues panel or the issue detail view. Each gap has one shared decision: whoever acts last sets it, and anyone can change or undo it.
- No teacher verification is needed. Teacher and student decisions count the same.
- Findings are regenerated on every analysis run, so each decision stores a copy of the finding and its analysis run. It also stores a fingerprint (team, goal, documents, description) that identifies the same gap in later runs, so the decision carries forward and each gap counts once.
- Decisions are never deleted. A new decision or an undo sets `revoked_at` on the previous one.
- Unreviewed gaps are the team's current findings with no decision. They are reported but are not part of the ratio.
- The time filter applies to when the decision was made.

**T6 review time (REQ-407).**
- Teachers monitor from the Overview (all teams as cards) and open a team's results page from it. Only time on a **team's results page** counts toward that team. The standalone Traceability Results page records nothing for T6.
- **Active time only.** The page beats every 30 s (`heartbeat-interval-ms`), but only while the tab is visible (Page Visibility API) and there was mouse, key or scroll activity in the last 2 minutes (`idle-threshold-ms`). When the tab is hidden or the teacher goes idle, one inactive beat closes the counted interval. The server adds the time between consecutive beats when the gap is at most `max-beat-gap-ms` (60 s). Open-to-close time is kept as `duration_ms` for reference only.
- **Reviews.** A review is every session by the same teacher on the same team where each session starts at most 30 minutes (`review-gap-ms`) after the previous one ended. Going back to the Overview and returning within 30 minutes stays one review. Review time = sum of its sessions' active time. A review with a session still beating is "in progress" and not counted yet.
- **Reported:** latest review, average review time, longest review, reviews over 10 min, and Teams met (teams whose average review ≤ 10 min). **Met when the average review time ≤ 10 min**; Over limit and Teams met are information only.
- **Not yet measurable.** The All teams result shows "Not yet measurable" until at least `targets.min-scored-teams` (3, shared with T2) teams have one finished review each.
- **Overview time** is recorded separately (`validation_overview_sessions`) and shown as a total and average in the All teams T6 detail line. It is given to no team.
- **Older sessions.** Sessions recorded before this change have no `page` (they came from either results page, and their time includes idle time). T6 leaves them out and shows how many were excluded; they stay in the table and in the export (`review_sessions.csv`, empty `page`).
- Sessions are keyed by user id and recorded for teachers only. Beats without a page or session id are not recorded.
- Settings are under `synctrace.validation.review.*`; keep the interval and idle threshold in step with `useReviewSession.js`. The T4 and T6 targets are `synctrace.validation.targets.precision-min-pct`, `review-max-ms` and `min-scored-teams`.

**Audit report.** No audit report (teacher or student) includes the measurable targets: they are developer data, read on the Metrics page and its exports.

**Endpoints.**

| Method | Path | Who |
|---|---|---|
| POST | `/api/synctrace/continuity/findings/{id}/review` `{decision, reason}` | teachers: any team; students: their own team (otherwise 403) |
| DELETE | `/api/synctrace/continuity/findings/{id}/review` | same; undoes the gap's current decision, whoever made it |
| POST | `/api/synctrace/validation/review-heartbeat` `{page: team_results\|overview, teamCode, sessionId, event: beat\|end, active}` | teachers only |
| GET | `/api/dev/metrics/access` | any signed-in user; returns `{developer: true\|false}` |
| GET | `/api/dev/metrics/summary` | developers only; returns the targets per team and overall |

Migrations: `V2__measurable_targets.sql`, and `V3__drop_goal_coverage.sql`, which removes the goal-coverage snapshot table V2 created. T2's version history uses its own table, `validation_goal_coverage_versions`, which Hibernate creates (`ddl-auto=update`); it is not cleared when links change, since it is the correction history. `V7__correction_goals_on_v1_stages.sql` and `V9__covered_cells_on_v1_stages.sql` record the `goals_complete_on_v1_stages` and `covered_cells_on_v1_stages` columns Hibernate adds to it (only the second is read now). The old "Finish correction" endpoint and its `validation_correction_snapshots` table (`V5__correction_snapshots.sql`) are no longer used; the table is kept as history and can be dropped by hand. T6 adds `page`, `client_session_id`, `active_ms` and `active_mark_at` to `validation_review_sessions` and a new `validation_overview_sessions` table; Hibernate adds both, no manual step. `V4__drop_review_reviewer_columns.sql` drops `reviewer_email`, `reviewer_role`, `reviewer_user_id` and `revoked_by_user_id` from `continuity_finding_reviews`: a decision no longer records who made or undid it.

---

## 1. What each metric measures

M4 (mapping stage finalization time) and M6 (continuity analysis run time) are no longer measured: they aren't part of the measurable targets. Their recording code was removed; see §4 for cleaning up the old data.

| ID | Metric | Target | One measurement is… | Stored in |
|----|--------|--------|---------------------|-----------|
| M1 | SMART Goal extraction run time | ≤ 5 min per run | one *Extract goals* request | `validation_events` (`metric_code = 'M1'`) |
| M2 | Component retrieval run time | ≤ 5 min per run | one *Extract components* from an IEEE Docs Evaluator report | `validation_events` (`M2`) |
| M3 | GitHub repository preprocessing time | ≤ 5 min per repository | one repository ingestion (each repository separately in *Ingest all*) | `validation_events` (`M3`, `repository_id`) |
| M5 | AI-suggested links accepted or edited | ≥ 70 % | every AI suggestion ever generated, with its decision | `mapping_suggestions` (view `ai_link_suggestions`) |
| M7 | Gaps with both an explanation and a recommendation | 100 % | one analysis run's coverage snapshot | `validation_analysis_coverage` |
| M8 | Audit report export time | ≤ 10 s per export | one audit report export (PDF / JSON / CSV) | `validation_events` (`M8`, `export_format`) |

### How results are judged

- **Timed metrics (M1, M2, M3, M8)** report count, median, max and min over *every* recorded run.
  - A run is **within target** only if it succeeded *and* finished within the target. Failed and timed-out runs count as misses.
  - **Met** means % within target ≥ `required-pct-within-target`, which defaults to 100 %, because "≤ 5 min per run" means every run.
  - With no runs, the result is "No data", which is neither met nor not met.
- **M5 rate** = (accepted + edited) ÷ (accepted + edited + rejected by a user). Pending suggestions (still undecided, discarded, or replaced by a newer generation) and system rejections (the target component was deleted) are shown but are not part of the rate. Met = rate ≥ 70 %.
- **M7 coverage** = gaps with both ÷ (gaps detected − provisional gaps), added up over the analysis runs that detected at least one gap. Blank text doesn't count as an explanation or a recommendation. Met = coverage ≥ 100 %.

### Changing targets

Every target and timing constant is in **one place**, `backend/src/main/resources/application.properties` (`synctrace.validation.*`), bound to `ValidationProperties`. Change a value there, or override it with an environment variable such as `SYNCTRACE_VALIDATION_TARGETS_M1MAXMS=45000`. No other code holds these numbers. The page reads them from the server.

---

## 2. Where each timer starts and stops

All timing happens on the **server**. Durations come from a monotonic clock (`System.nanoTime()`). `started_at` and `ended_at` are UTC timestamps used for filtering. Every timer goes through one helper, `ValidationTiming.time(...)`, and the timing wraps the whole operation, so AI calls, GitHub calls and retries are included.

| Metric | Code (wrapped call) | Timer starts | Timer stops |
|---|---|---|---|
| M1 | `ProposalAnalysisController.extractSmartGoals` (report's SMART Goals section via `SmartGoalsSection`, else `ProposalAnalysisService.extractSmartGoals`) | after the request is validated, before the evaluation report is loaded | the draft goals are ready to show for review. When the proposal's evaluation report has a SMART Goals section, the goals are read from it on the server. Otherwise this includes the Drive download, page rendering, the AI call and up to 3 attempts. Reviewing and saving the drafts afterwards is not part of M1. |
| M2 | `TraceComponentController.extractTraceComponents` | before loading the evaluator report (`evaluation_history`) | the extracted components are saved. This step makes **no AI call**: it reads the report's Diagram Analysis. |
| M3 | `GitHubRepositoryLinkService.ingest` (linked repositories, including *Ingest all*), `GitHubController.ingestUnlinkedRepository` (by URL) | before the repository is marked INGESTING | after the final INGESTED or FAILED status is saved. Includes the branch lookup, tree listing, every file download and GitHub rate-limit retries. |
| M7 | right after the recommendations step of *Run analysis* finishes or fails | — | coverage is counted from the team's findings and their recommendations |
| M8 | `AuditExportController.exportAuditReport` → `AuditExportService.exportAuditReport` | before the report is built | the file bytes are rendered (`item_count` = file size in bytes) |

### Status of a run

- **success**: the operation completed.
- **timeout**: the error was a timeout anywhere in its cause chain (socket or HTTP timeout, or an exhausted retry time limit).
- **failed**: any other error. The message is kept in `error_message`.

Requests rejected **before any work** are not runs and are not recorded: access denied, a duplicate "already in progress", or an unsupported export format.

### Writes never block or break anything

The timer only *hands* the finished record to `ValidationRecorder`, which writes it on a single background thread. A failure to record is logged (`Validation metric … could not be recorded`) and dropped. The user's action and its response are never affected. `validation_team_summary` is refreshed from the same background thread after each write.

### M5 suggestion record

Every AI suggestion is kept in `mapping_suggestions`, and nothing is deleted any more:

- *Accept* and *Edit* store `resulting_link_id` (the first staged link created) and `resulting_link_count`. The links keep their origin `AI_ACCEPTED` / `AI_EDITED`.
- *Reject* keeps the row as `REJECTED`.
- *Discard*, and generating a new set of suggestions, leave the earlier undecided rows as `PENDING` with `withdrawn_at` and `withdrawn_reason = discarded | superseded`. They're hidden from the review list exactly as before.
- A suggestion whose target component was deleted is `REJECTED` with `system_rejected = true`.
- Each decision records `decided_by_user_id` and `decision_method = single | accept_all`.

---

## 3. How to export after a validation session

1. **Before or after the session (optional):** in **SyncTrace → Metrics**, choose *Period → Validation session → New session*. Enter a name such as "Validation session — Nov 25, 9–11 AM", the date, the start and end time, and the teams (taken from the team filter). Sessions are only saved filters; recording happens regardless.
2. After the session, open **Metrics** and pick:
   - **Period:** the validation session, a date range, or *All time*.
   - **Teams:** *All teams*, or click one or more team codes.
3. Click **Export** and choose **CSV (zip)** or **Excel (.xlsx)** from the menu that opens. The file covers exactly the teams and period shown.

| Export | Contents |
|---|---|
| **CSV (zip)** | `summary.csv`: one row per team (and All teams) with each target's figures and result, plus the raw files `run_times.csv`, `goal_coverage_versions.csv`, `ai_suggestions.csv`, `finding_reviews.csv`, `diagnosis_coverage.csv`, `review_sessions.csv` and `overview_sessions.csv`. |
| **Excel** | One workbook with a **Summary** sheet plus the raw rows of each target (T1–T7; T2 and T6 have two sheets each). |

Exports contain team codes and user IDs (Supabase user IDs) only, never names or emails. Text that a spreadsheet could execute as a formula is prefixed with `'`.

**Direct API (developer login required):** `GET /api/dev/metrics/export?format=zip|xlsx&teamCodes=A,B&sessionId=1` or `&from=2026-11-25T01:00:00Z&to=2026-11-25T03:00:00Z`. Everyone else gets **403** from every `/api/dev/metrics/*` endpoint except `/access`. The recording heartbeats stay at `/api/synctrace/validation/stage-heartbeat` (all users) and `/review-heartbeat` (teachers).

**Straight from the database:** the same data is in the tables named in §1.

---

## 4. Database and migrations

- The validation-metrics schema was created by `backend/src/main/resources/db/migration/V1__validation_metrics.sql` (later V2, V3). It creates `validation_events`, `validation_stage_sessions`, `validation_analysis_coverage`, `validation_sessions` and `validation_team_summary`, adds nullable columns to `mapping_suggestions`, and creates the view `ai_link_suggestions`.
- **M4 and M6 cleanup.** `validation_stage_sessions` (M4) and `validation_team_summary` (the old per-metric summary, which nothing read) are no longer used; `validation_events` keeps T1 and T7 rows but its `M6` rows are no longer used. `V6__drop_m4_m6.sql` drops them; run it by hand once this code is deployed (until then, a running older build recreates the tables). Hibernate never drops tables itself.
- **Flyway has been removed.** These scripts are already applied to the shared database and are kept for reference only; the app no longer runs them and no `flyway_schema_history` table is kept.
- Tables and columns for entities are managed by Hibernate (`ddl-auto=update`). Views, special indexes and drops are not: run that SQL by hand (the V1–V3 scripts are safe to re-run on a new database, in order).
- ⚠️ `./mvnw test` starts the full application (`IeeeDocsEvaluatorApplicationTests`), and Hibernate updates **whatever database `SPRING_DATASOURCE_URL` points to**. Point it at a test database when running tests.

## 5. Tests

| Test | Covers |
|---|---|
| `ValidationTimingTest` | durations, item counts, failure / timeout / not-a-run paths, the original exception passing through, a broken recorder not affecting the action |
| `ActiveTimeTest` | active time between heartbeats (used by T6): idle gaps, hidden tabs, interleaved beats |
| `MappingSuggestionMetricsTest` | rejected rows kept, accept/edit resulting links, discard/regenerate withdrawing instead of deleting, stale = system rejection, accept-all |
| `CoverageCalculatorTest` | blank text, provisional exclusion, failed recommendation step |
| `ValidationMetricsAccessTest` | a student gets 403 on the page data, exports and sessions; T6 review heartbeats are teachers-only |
| `ValidationExportServiceTest` | ZIP files and headers, Excel sheets, no emails, CSV escaping |
| `MetricHookTest` | a hooked endpoint records one event and responds exactly as before |
| `ValidationMetricsEndToEndTest` (opt-in) | a full session for a fresh test team through the real controllers, database, recorder and exports. The AI and Google Drive are faked; GitHub is real. |

Run the end-to-end test with:

```bash
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/synctrace_test \
SPRING_DATASOURCE_USERNAME=... SPRING_DATASOURCE_PASSWORD=... \
./mvnw test -Dtest=ValidationMetricsEndToEndTest -De2e=true -De2e.out=/tmp/e2e
```

It links `octocat/Spoon-Knife`, so it needs network access and a database where that repository isn't linked yet.

---

## 6. Known limits

**Timing scope**
- **Server time, not user-perceived time.** Durations exclude network transfer, browser rendering and a backend cold start (if the host sleeps when idle).
- **M2 contains no AI time.** It times reading an already-evaluated report. The IEEE Docs Evaluator's own analysis is a separate, earlier step.
- **M1 stops when the drafts are ready**, not when the reviewed goals are saved.

**Runs and results**
- **M3 partial ingestions count as success.** If GitHub's rate limit stops an ingestion early, the run is still `success` with fewer files (`item_count`). Add a `GITHUB_TOKEN` in System Settings before validation sessions.
- **Rejected requests are not runs.** A 403, a 400 for a bad format, or a 409 duplicate run leaves no record.
- **M7 is a snapshot taken right after the recommendation step**, on the background thread. A second analysis started within milliseconds could change what it sees.

**Definitions not yet in the code**
- **"Provisional" gaps are not defined in SyncTrace yet**, so `gaps_provisional` is always 0. The rule is one predicate, `CoverageCalculator.NO_PROVISIONAL`. Defining it changes only M7's denominator, not readiness.
- **History starts with this release.** Suggestions discarded before the upgrade were deleted by the old code and can't be recovered.

**Recording and storage**
- **Recording is best-effort by design.** If the background queue (1,000 writes) is full, or the server stops before queued writes run, those records are lost; this is logged. It assumes one backend instance, which is how SyncTrace is deployed.
- **Timestamps.** The new tables store UTC (`timestamptz`). `mapping_suggestions` keeps its existing server-local `timestamp` columns, which the exports convert to UTC.
