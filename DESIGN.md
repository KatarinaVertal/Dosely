# Dosely — Design Document

## 1. Overview

Implement Dosely, an offline Android app for daily dose schedules, reminders, dose responses, and supply tracking. Read this document together with [PROJECT.md](PROJECT.md) and [SPEC.md](SPEC.md). PROJECT.md defines the technology stack and MVP scope. SPEC.md defines the acceptance criteria and governs observable behavior. Use this design for the screen layout, architecture, persistence, and Android integration. Keep the existing repository setup where it fits these requirements. The app already exists; the status of each implementation step is in Section 10.

## 2. Scope and implementation decisions

The technology list is in [PROJECT.md](PROJECT.md) section 5.

The core features will run on the device without a backend server or an internet connection.

### 2.1 Platform and delivery

Develop Dosely as a native Android app on Windows using Android Studio. Build a debug APK with Gradle and run it on an Android emulator or install it on an Android phone. The core workflow works offline and stores data locally with Room.

## 3. Navigation and screens

### 3.1 Main user flow

Launch into **Today**. Open **My Items → Add item** to create an item and optionally configure a daily schedule and supply. Saved times feed Today and its read-only previews. Dose responses update Today and, when applicable, the tracked count in **Refills**. Open **Item Details** from either list to review the saved settings. Follow [WIREFRAMES.md](WIREFRAMES.md) for screen states, actions, and return destinations.

| Destination | Entry and layout | Actions |
|---|---|---|
| Today | Default bottom tab. Title the screen **Today**, **Tomorrow** or the weekday of the selected day, with the date below. Keep a selected later date as an absolute date across midnight and recompute its title, rows and actions for the new current day; when it becomes the current day, show it as the current-day view. A selected current day moves to the new current day (SPEC AC 3.1.2). Show Today followed by five selectable dates in a horizontally scrollable date strip. The strip is always shown, also on the first launch with no item or dose, with Today selected; the empty state sits below it, and a selected day without doses shows that day's own text. Current-day rows show local scheduled time, item name and status, ordered by scheduled time. Show a separate Yesterday section only when eligible rows exist. After a time zone change, show a one-time, non-blocking notice (Section 4.4). A snoozed dose shows its reminder time on the card. | Taken, Skip, Remind later, or Undo according to the dose state. A snooze is confirmed by a snackbar. Future previews have zero dose actions. |
| My Items | Bottom tab. Place live name search above All, Medication, Supplement, and Other category filters. Show each item's name, category, next scheduled time or **No schedule**, and a notes indicator when notes are present. For scheduled items, show a filled bell when dose reminders are enabled and a crossed-out bell when they are disabled. Hide the bell when the item has no schedule. Show remaining doses when supply tracking is enabled. | Select a row to open Item Details. Use Add item to open the form. Clearing search preserves the selected category. |
| Item Details | Child screen. Show three cards: name and category with notes; sorted daily times with the dose reminders switch; remaining count and threshold when tracked. Place Delete item separately at the bottom. | Each card's pencil opens the prefilled form with only that section expanded; **Add schedule** replaces the schedule pencil when there is no schedule. The reminders switch saves at once. Allow a manual count update (**Update count**, tracking on) here and in Refills using the same save command. Confirm deletion in a dialog. |
| Add item / Edit item | One scrollable form. Show name and category first. Use expandable Basic information, Daily schedule, and Supply tracking sections. Basic information contains Name, Category, and Notes. Start with Basic information expanded and the two optional sections collapsed in Add mode. Prefill saved values in Edit mode and expand only the section the form was opened for. | Add or remove time rows with a time picker; keep the rows in chronological order. Ask before discarding a changed draft. Show Dose reminders within Schedule. Show count and threshold when tracking is enabled. Commit the entire form on Save. |
| Refills | Bottom tab. Render nonempty Low stock, In use, and No schedule groups in that order. Show name and remaining count. Sort each group by count ascending, then name and stable item ID. | Tap the row for Item Details or the pencil for a quick editor with direct entry, **−**, **+**, and **Save**. |

Use the same item ID for navigation, row keys, and every write. Names may repeat. Search with a case-insensitive substring match on the name and combine it with the category predicate. Validate the trimmed name, the category, unique daily times, and the count and threshold fields at save. Accept zero and nonnegative whole numbers within the storage range. Show field errors and keep the draft available on failure. Persist Unicode names and free-text notes. Opening or closing a section does not alter its draft values. Use a concise empty state for each tab and the specified **No matching items** copy for filtered results.

### 3.2 Ocean Blue light theme

Use a light-only Material 3 theme with static colors. The layout mockups are in [WIREFRAMES.md](WIREFRAMES.md).

| Role | Value |
|---|---|
| Primary / on primary | `#075985` / `#FFFFFF` |
| Primary container / on primary container | `#D9F0FF` / `#0B3650` |
| Background / surface | `#F5F9FC` / `#FFFFFF` |
| On surface / secondary text | `#142B3A` / `#465D6B` |
| Error and stock warning text | `#B42318` |

Use standard Material typography, 16 dp screen gutters, and touch targets of at least 48 dp. Allow action buttons to wrap for large text. Use visible labels for dose status, selected dates, destructive actions, and **Out of stock**. In Refills, the **Low stock** heading and highlighted count communicate low stock together. Use text labels and accessibility semantics for state changes and icon-only controls. Keep the date strip and list scrollable on narrow screens.

Card and action styles for Today and Item Details:

| Element | Style |
|---|---|
| Screen title and date | 32 sp title, 14 sp date in secondary text |
| Cards | Surface, 16 dp corners, 1 dp border `#C3D3DE`, 16 dp padding, 12 dp between cards and inside them |
| Overdue dose card | Border `#E7A49D` |
| Dose time and name | 22 sp bold time above a 16 sp medium name |
| Status label | Rounded label at the top right. Overdue: `#7A271A` on `#FEE4E2`. Pending, Taken and Missed: `#2F4A5C` on `#E1EBF2`. |
| Reminder line | Bell icon and text on primary container, 8 dp corners |
| Dose actions | **Taken** filled primary, **Skip** outlined, **Remind later** text button, **Undo** outlined; 48 dp high |
| Section headings in Item Details | 16 sp medium in primary, pencil icon button at the right |
| Dose times in Item Details | Labels on `#EEF4F8`, 8 dp corners |
| Stock | 28 sp numbers; the remaining count uses the error colour when low or out; **Low stock** label as the Overdue label; **Update count** tonal button on primary container |
| Delete item | Error-coloured text button with icon below a divider |

At large font sizes rows may stack and buttons wrap (SPEC ACC-1).

## 4. Data model and persistence

### 4.1 ER overview

```mermaid
erDiagram
    ITEM ||--o{ DAILY_DOSE_TIME : defines
    ITEM ||--o{ DOSE : owns
    DAILY_DOSE_TIME o|--o{ DOSE : generates
    DOSE ||--o| DOSE_REMINDER : has
    ITEM ||--o{ STOCK_ALERT_EVENT : generates
```

A dose belongs to exactly one item. Its source daily time is optional so a saved dose can survive removal of that time. A dose has at most one current reminder plan. Pending cancellation records carry Android identities independently of deleted rows.

### 4.2 Schema (SQLite)

Room creates and versions the database. The SQL below defines the logical v2 schema for the Room entities, indexes, foreign keys and repository invariants. Room manages the schema version and foreign-key enforcement. Export the Room schema and use explicit migrations for subsequent versions. Version 2 (step 8) adds only `doses.zone_displaced` (Section 4.4). The migration from version 1 runs `ALTER TABLE doses ADD COLUMN zone_displaced INTEGER NOT NULL DEFAULT 0`. It keeps every existing row of every table unchanged and gives every existing dose `zone_displaced = 0`; no destructive fallback is used. Enforce any custom `CHECK` constraints that Room entity annotations cannot express through repository validation within the same write transaction. Store instants as epoch milliseconds and local dates as ISO `YYYY-MM-DD`. Store booleans as 0 or 1.

```sql
-- Schema v2 (v1 plus doses.zone_displaced)
CREATE TABLE items (
    id                      INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    name                    TEXT NOT NULL CHECK (length(trim(name)) > 0),
    category                TEXT NOT NULL CHECK (category IN ('MEDICATION', 'SUPPLEMENT', 'OTHER')),
    notes                   TEXT,
    reminders_enabled       INTEGER NOT NULL DEFAULT 0 CHECK (reminders_enabled IN (0, 1)),
    has_ever_had_schedule   INTEGER NOT NULL DEFAULT 0 CHECK (has_ever_had_schedule IN (0, 1)),
    supply_tracking_enabled INTEGER NOT NULL DEFAULT 0 CHECK (supply_tracking_enabled IN (0, 1)),
    remaining_count         INTEGER CHECK (remaining_count >= 0),
    low_stock_threshold     INTEGER CHECK (low_stock_threshold >= 0),
    manual_count_revision   INTEGER NOT NULL DEFAULT 0 CHECK (manual_count_revision >= 0),
    CHECK (
        supply_tracking_enabled = 0 OR
        (remaining_count IS NOT NULL AND low_stock_threshold IS NOT NULL)
    )
);

CREATE TABLE daily_dose_times (
    id            INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    item_id       INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    minute_of_day INTEGER NOT NULL CHECK (minute_of_day BETWEEN 0 AND 1439),
    active_from   INTEGER NOT NULL
);
CREATE UNIQUE INDEX ux_daily_dose_times_item_minute
    ON daily_dose_times (item_id, minute_of_day);

CREATE TABLE doses (
    id                                INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    item_id                           INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    daily_dose_time_id                INTEGER REFERENCES daily_dose_times(id) ON DELETE SET NULL,
    original_date                     TEXT NOT NULL,
    minute_of_day                     INTEGER NOT NULL CHECK (minute_of_day BETWEEN 0 AND 1439),
    scheduled_at                      INTEGER NOT NULL,
    status                            TEXT NOT NULL DEFAULT 'PENDING'
                                      CHECK (status IN ('PENDING', 'TAKEN', 'MISSED')),
    responded_at                      INTEGER,
    response_local_date               TEXT,
    response_revision                 INTEGER NOT NULL DEFAULT 0 CHECK (response_revision >= 0),
    stock_deducted                    INTEGER NOT NULL DEFAULT 0 CHECK (stock_deducted IN (0, 1)),
    manual_count_revision_at_response INTEGER CHECK (manual_count_revision_at_response >= 0),
    zone_displaced                    INTEGER NOT NULL DEFAULT 0 CHECK (zone_displaced IN (0, 1)),
    CHECK (
        (status = 'PENDING' AND responded_at IS NULL AND response_local_date IS NULL) OR
        (status IN ('TAKEN', 'MISSED') AND responded_at IS NOT NULL AND response_local_date IS NOT NULL)
    ),
    CHECK (
        (stock_deducted = 0 AND manual_count_revision_at_response IS NULL) OR
        (stock_deducted = 1 AND status = 'TAKEN' AND manual_count_revision_at_response IS NOT NULL)
    )
);
CREATE UNIQUE INDEX ux_doses_item_date_minute ON doses (item_id, original_date, minute_of_day);
CREATE INDEX ix_doses_date_time ON doses (original_date, scheduled_at);
CREATE INDEX ix_doses_daily_time ON doses (daily_dose_time_id);

CREATE TABLE dose_reminders (
    dose_id       INTEGER PRIMARY KEY NOT NULL REFERENCES doses(id) ON DELETE CASCADE,
    kind          TEXT NOT NULL CHECK (kind IN ('SCHEDULED', 'SNOOZED')),
    due_at        INTEGER NOT NULL,
    plan_revision INTEGER NOT NULL CHECK (plan_revision > 0),
    state         TEXT NOT NULL CHECK (state IN ('PENDING', 'PROCESSED', 'CANCELLED'))
);
CREATE INDEX ix_dose_reminders_state_due ON dose_reminders (state, due_at);

CREATE TABLE stock_alert_events (
    id            INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    item_id       INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    created_at    INTEGER NOT NULL,
    state         TEXT NOT NULL CHECK (state IN ('PENDING', 'POSTED', 'BLOCKED'))
);
CREATE INDEX ix_stock_alert_events_item ON stock_alert_events (item_id);
CREATE INDEX ix_stock_alert_events_state ON stock_alert_events (state, id);

CREATE TABLE pending_platform_cancellations (
    id           INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    kind         TEXT NOT NULL CHECK (kind IN ('ALARM', 'NOTIFICATION')),
    platform_key TEXT NOT NULL
);
CREATE UNIQUE INDEX ux_pending_platform_cancellations
    ON pending_platform_cancellations (kind, platform_key);
```

The database starts with an empty cabinet. The three category labels come from the app. Item names may repeat. Write response and stock changes together. Store the response's local date to support Yesterday visibility after a response. Capture the count revision only when a Taken response deducts a dose.

Advance the reminder plan revision on replacement or cancellation. Keep the latest revision in the reminder row while the dose exists, including after cancellation or processing. A processed notification can still accept an eligible action carrying its current revision. On deletion, record the affected platform keys before cascading, then remove those Android alarms and notifications after commit. Clear cancellation records after successful reconciliation.

### 4.3 Derived concepts (computed, not stored)

| Concept | Definition |
|---|---|
| Has schedule | At least one row exists in `daily_dose_times` for the item. |
| Next scheduled time | Earliest upcoming resolved occurrence from the saved daily times in the device's current zone. |
| Overdue | A Pending dose whose scheduled instant has passed. |
| Undo available | A recorded Taken or Missed response with `now < responded_at + 900000` whose original date is not after the current local date. A dose that a zone change moved to a future day has no Undo. |
| Undo restores stock | The response deducted one dose and its saved manual count revision still matches the item's current revision. |
| Snooze available | A Pending dose for the current local date at or after its scheduled instant, while its item has a schedule and dose reminders enabled. |
| Today and Yesterday | Current-date occurrences plus eligible prior-date rows. Apply the calendar and Undo rules below. |
| Future preview | Read-only daily dose projection for one of the next five local calendar dates. |
| Low stock | Supply tracking is enabled, a schedule exists, and remaining count is at or below threshold. |
| Out of stock | Supply tracking is enabled, a schedule exists, and remaining count is zero. |
| Refills group | For tracked items, apply Low stock first, In use for scheduled items above threshold, and No schedule for items without daily times. |

### 4.4 Planning and calendar rules

- Store daily schedules as local wall-clock times. Store the original identity of each occurrence as item, scheduled local date, and time. Resolve the next scheduled instant using the current device time zone. Use one occurrence in a daylight-saving overlap and shift a time in a gap forward by the gap. This is a technical default for ambiguous calendar times.
- Plan current-day occurrences and a rolling future horizon covering all five preview days. Reconcile from Room on app launch or resume, after changes, and through an AlarmManager maintenance callback before that horizon runs out. Extend the horizon even when the app has no visible activity. When recovering from downtime, fill missing occurrences for Today and Yesterday using the persisted schedule and its activation cutoff. Reconcile elapsed occurrences before applying any schedule edit so removing a time preserves its elapsed occurrences. Apply the original activation cutoff to avoid generating a past dose from a newly created schedule. Separate occurrence reconstruction from notification delivery.
- A schedule save uses one transaction and one captured time. Preserve elapsed and responded doses, remove affected future pending occurrences, add valid future occurrences for new times and refresh affected reminder plans. Changing a time is a removal plus an addition. This also applies to a future pending dose whose response was undone: removing its time and saving deletes it, and adding the same time back in a later save creates a new occurrence that gets a new reminder plan if reminders are enabled. Undo precedence (Section 6) covers only the occurrence that was answered. Reuse an existing occurrence if an edit would otherwise create a duplicate in the same item/date/time slot. Cancel all scheduled and snoozed plans when the last time is removed. Keep an existing snooze for a preserved elapsed dose when the item still has a schedule and reminders remain enabled.
- New items start without supply tracking. Enable dose reminders on first schedule creation. Preserve the saved reminder toggle when editing an existing schedule. With an empty schedule, reminders and snooze are unavailable regardless of the stored toggle.
- Partition Today using local calendar dates. On the current day show all occurrences for that date. Expose a previous-day dose under **Yesterday** while it is Pending, whether it was never answered or its response was undone after midnight, or while a response originating on the previous day is still undoable. The stored status decides; no rollover marker is kept. A dose answered while shown under **Yesterday** stays there through the day. A dose answered before midnight and shown solely for Undo leaves that section on expiry. Any otherwise hidden answered dose remains visible while Undo is valid, including across a second midnight. Identify the original date for carried rows. Reevaluate visibility immediately after Undo, on resume, at midnight and at the expiry deadline.
- **Decision: Undo of a previous-day dose after midnight (Yesterday exception, SPEC AC 3.2.8).** A previous-day dose answered before midnight and undone after midnight returns to Pending and shows under **Yesterday** as **Overdue** with its original date and time, so the user can mark it again. Its original reminder stays cancelled, also after the item's reminders are turned off and on (Section 6). Undo of a dose older than yesterday removes it from Today.
- **Decision: Undo after a zone change (SPEC AC 3.2.8).** If a zone change moves an answered dose's original date to a future day, the dose leaves the main current-day view. It shows only in that day's read-only preview with its stored status and no actions. Undo is unavailable while the dose belongs to a future day, even before the original absolute deadline. The Undo command rejects it as well. The zone change does not rewrite the response or re-arm a cancelled reminder. Today adds no section or notice for the dose and does not show its date in the previous zone. A previous-day dose still within its Undo window keeps the Yesterday exception above. Test: after a westward zone change that moves the date to tomorrow, Undo is absent from Today, the preview row shows its status without actions, and the Undo command is rejected.
- **Decision: time zone change notice (SPEC AC 2.3.5, step 10).** Persist the last observed zone ID in a small app preference outside Room, so the notice needs no schema change. When a reconciliation entry point (launch, resume, `ACTION_TIMEZONE_CHANGED`) sees a different zone, store the new ID and set a pending-notice flag. The next time Today is shown, show a short-duration, non-blocking snackbar with the time zone notice (WIREFRAMES.md, User-facing texts). Clear the flag once it is shown, so it appears once. Do not show it on the first launch, when there is no stored zone yet.
- Pending becomes visually **Overdue** when its original scheduled time passes. Snooze retains the original scheduled time and list ordering. Only Skip stores Missed. After the Yesterday display window ends, an unanswered occurrence falls out of the list without a stock change or an automatic status write.
- During a zone change, preserve recorded and already elapsed occurrences (except a displaced dose, see the decision on `zone_displaced` below), re-resolve future pending scheduled reminders against the new zone, and retain snooze and Undo deadlines as absolute instants. Recompute the calendar windows immediately. Render preview dates with no mutations available.
- **Decision: reminders that the zone change moves into the past.** Re-resolve a scheduled reminder to its new local time. If that time has already passed in the new zone, expire the plan without delivering it late. Expiring a plan sets its state to `PROCESSED` without posting a notification, exactly like a delivery blocked by Android, and cancels any alarm still armed for it; the schema has no separate expired state and none is added. A snoozed reminder keeps its original absolute delivery instant, whatever the zone. Verify both rules in steps 8–9, now that **Remind later** and alarms work (step 7).
- **Decision: only a dose displaced by a zone change can return to the future (`zone_displaced`, schema v2).** A Pending dose whose time had not yet passed and that a zone change moves into the past is marked `zone_displaced = 1` in the same transaction as the re-resolution. On every later zone change:
  - A dose with `zone_displaced = 0` whose time has passed keeps its stored instant. A dose that was already Overdue before the first zone change therefore stays Overdue after any number of zone changes.
  - A Pending dose with `zone_displaced = 1` whose re-resolved time is still in the future moves to that time, and the flag returns to 0.
  - A Pending dose with `zone_displaced = 1` whose re-resolved time is still in the past keeps its stored instant and its flag, so a later zone change can still return it.
  - A dose whose time has not yet passed follows the new zone as before.

  The rule depends only on the dose, so it also applies to items with reminders off. It does not apply to a dose of a removed time (orphan rule below), also when the last time was removed and the item has no schedule at all: such a dose is not re-resolved and stays where it is. A dose of an item that never had a schedule does not exist, because every dose is generated from a daily time; the doses of an item without a schedule are therefore all doses of removed times. A recorded response and Undo do not change the flag. A dose returned to Pending by Undo can therefore move back to its future time, but its cancelled reminder is not planned again (next decision and Section 6).
- **Decision: a later zone change moves the dose back into the future (SPEC AC 2.3.5).** When a later zone change, for example a return trip, moves a displaced dose back into the future, plan a reminder for it again only if the dose is still eligible: it is Pending, never had a recorded response, and the item still has a schedule and dose reminders enabled. If its `dose_reminders` row is `PROCESSED`, or `CANCELLED` while the dose never had a recorded response, reuse it: set it to a `SCHEDULED` plan at the re-resolved instant, state `PENDING`, and increase `plan_revision`, so callbacks and actions of the earlier plan are rejected as stale. If the dose has no plan row, create a new one as for any future occurrence. A never-answered dose's plan can only have been cancelled because reminders were turned off or the schedule was removed, so it is planned again exactly once when the dose returns with a schedule and reminders on. The result is the same whether reminders were turned on while the dose was displaced or after its return: turning reminders on re-arms such a dose once it is back in the future, including a `PROCESSED` plan whose dose has since moved to a new future time. A plan cancelled by Taken or Skip belongs to an answered dose and stays cancelled after Undo, so Undo precedence (Section 6) still holds. A stale Taken, Skip or Remind later from an earlier notification changes neither the dose nor the stock and arms no alarm. The schema does not tell an expired plan from a delivered one; both are `PROCESSED`. So if the dose's earlier reminder was already delivered and left unanswered, the dose can get a second reminder. It uses the same notification identity, so it replaces an earlier notification that is still shown rather than adding another one. This trade-off is accepted.
- **Decision: a dose whose schedule time was removed stays in the past (orphan rule).** A dose is an orphan when its `daily_dose_time_id` is NULL, which `ON DELETE SET NULL` (Section 4.2) sets when a schedule save removes its daily time; no schema change is needed. The rule is uniform: it also holds when the last time was removed and the item has no schedule at all. Saving a schedule deletes only the future pending occurrences of a removed time. A Pending dose that a zone change displaced into the past is elapsed in the current zone, so it survives the removal like every other elapsed occurrence and becomes an orphan. The rule covers every Pending orphan, displaced or not: a never-displaced one arises when a future dose is answered early, its time is removed (an answered dose survives the removal) and the response is undone; a zone change leaves it at its stored instant with `zone_displaced = 0`, no plan change and no alarm. While it is an orphan, a zone change does not re-resolve it: a displaced one keeps its stored past instant and `zone_displaced = 1`, so it does not move back into the future after the return to the original zone, and it stays an ordinary past Pending dose under the Today and Yesterday rules (Overdue, or under Yesterday). It gets no reminder: the plan creation for future occurrences and the re-arming when reminders are turned on (Section 6) skip an orphan, whatever the order of removal, toggling reminders off and on, and return. Its existing `PROCESSED` or `CANCELLED` plan row stays as it is, and no alarm is armed for it. A dose whose time is kept is unaffected (previous decision: returns and is planned exactly once). A dose of an item that never had a schedule does not exist, because doses are generated only from daily times. Saving the same time again later creates a new time row and re-links the orphan of the same item/date/time identity only if the planning window still generates that slot (an added time never creates a past occurrence); no second dose is created for the slot (`ux_doses_item_date_minute`). **Re-link rule:** right after an orphan is re-linked to a time row, whichever path re-links it (a save that adds the time again, also together with turning reminders on, or a reconciliation pass such as the return pass of a zone change), it is an ordinary dose of a kept time and the normal rules apply to it in that same transaction. A displaced Pending dose is re-resolved at once: if the current zone puts its time in the future it moves there and `zone_displaced` returns to 0; if its time is still past it keeps the flag, and a later zone change can return it. If the dose is then Pending, never answered (`response_revision` 0) and in the future, and its item has a schedule with dose reminders on, it is planned exactly once: a `PROCESSED` or never-answered `CANCELLED` plan row is reused as a `SCHEDULED` plan with `plan_revision` increased, and a missing row is created. A dose that was answered and undone keeps its cancelled row (Undo precedence). A dose that remains an orphan is never moved and never planned. This changes no Today rule. Editing a time is a removal plus an addition, so the occurrences of the old time are orphans after the edit and the new time starts with new occurrences; an occurrence keeps its original identity (item, date, time) and is never rewritten to the edited time.
  - **Known MVP limitation:** a Pending orphan that was never displaced and stays at its stored instant can show a time label and a status that disagree in Today for a few hours after a zone change. The label comes from the minute of the day and Pending or Overdue from the stored instant, so it can read "20:00 · Pending" until that instant passes. The dose never appears under the wrong day, and there is no effect on data, stock or alarms.
- **Zone change with the app open and the same local date.** A zone change must reconcile future pending occurrences and scheduled reminder plans even when the app stays in the foreground and the local date does not change. Re-projecting Today alone is not enough. A scheduled reminder whose new time has passed is not sent late, and a snoozed reminder keeps its original delivery instant.

## 5. Project structure and internal interfaces

Use one Android app module with Compose Material 3. Use a single activity with a navigation host. Give each screen a ViewModel that exposes immutable UI state and accepts UI events. Observe Room with flows and collect them with lifecycle awareness. Use an application-scoped repository and share the same dose and stock commands between screen events and broadcast receivers. Keep Android scheduling, notification posting, and permission checks behind platform adapters. Use constructor injection and an injectable clock and zone provider. Resolve the current date and zone at use time.

### Package responsibilities

Keep these packages inside the existing app module. Use the repository's existing base package.

| Package | Owns |
|---|---|
| `ui` | Compose routes, screen state, ViewModels, forms, and theme. |
| `domain` | Dose eligibility, date-window projection, reminder planning rules, and stock qualification. Make these functions callable with explicit time and zone inputs. |
| `data` | Room entities and DAOs, transactional commands, and queries that stream saved state. |
| `reminders` | AlarmManager adapter, notification posting and settings, Android receivers, and alarm reconciliation. |

### Contracts between packages

| Contract | Inputs and outputs |
|---|---|
| Item commands | Accept an item ID and validated form data for edit, or form data for create. Return the saved ID or a validation error. Use the same manual count command from Item Details and Refills. A separate command sets the reminder toggle from Item Details; it runs the same reconciliation, cancellation and permission handling as a form save and does not change other fields. |
| Dose command | Accept dose ID, action, and the expected revision from the caller. Return applied, stale, or unavailable. Commit dose and stock changes together and persist the Android operations that need reconciliation. |
| Today projection | Accept saved occurrences, their reminder plans, whether Dosely's notifications are enabled in the app-level setting (SPEC AC 2.3.3), current time and zone, and selected local date. Return ordered rows with status labels, valid actions, the due time of a pending snooze, whether it is blocked, and the next time a visible row needs to refresh (including when a snooze time passes). |
| Reminder reconciliation | Compare persisted plans and pending operations with Android alarms and notifications. Use the plan revision to cancel or replace obsolete work on retry. |

Compose and notification receivers call the same transactional commands. The repository reads the clock again at command execution, so a stale screen or notification cannot extend a dose action's eligibility.

## 6. Dose actions and transaction boundaries

| Command | Guard and state change | Reminder effect |
|---|---|---|
| Taken | Eligible pending dose. Save Taken, response timestamp and a new response revision. If tracked count is positive, decrement exactly once and save the deduction flag and current manualCountRevision on the same response. | Cancel the reminder plan and dismiss the posted dose notification. |
| Skip | Eligible pending dose. Save Missed and record the time and response revision. Leave count unchanged. | Same cancellation as Taken. |
| Remind later | Pending, original scheduled date equals the current local date, now is at or after the scheduled instant, schedule exists, and dose reminders are enabled. Store a snoozed plan due 15 minutes after the action. Return its due time so Today can confirm it. The card line is shown only while the plan is SNOOZED, PENDING and due in the future, so it needs no new column. | Replace the previous plan and dismiss any notification for the occurrence. Apply the in-app availability rule even when Android blocks notification delivery. |
| Undo | Match the current response revision and require now to be before response time plus 15 minutes. Restore Pending and clear response metadata. Restore exactly one only when that response deducted one and the current manualCountRevision still matches its snapshot. | Keep the reminder cancelled. |
| Dismiss notification | No response is recorded. | Clear the displayed notification only. |

Accept Taken and Skip only for pending occurrences eligible in Today or Yesterday. Validate Undo independently of the ordinary visibility window, but reject it while the dose's original date is after the current local date (Section 4.4). Compare expected response revisions and current notification plan revisions inside the transaction. Advance the response revision on Undo too. Treat a repeated Snooze from an obsolete notification as stale. Fresh in-app Snooze requests can replace a pending snooze.

**Decision: Undo takes precedence over re-enabling reminders.** A reminder cancelled by a Taken or Skip response stays cancelled after Undo. Turning the item's dose reminders off and back on does not restore it. When reminders become active again, re-arm only future pending occurrences that never had a recorded response. The same rule applies when a zone change returns a displaced dose to the future (Section 4.4): a never-answered dose gets its reminder again exactly once, and an answered dose never does. A dose whose schedule time was removed (orphan rule, Section 4.4) gets no reminder at all and does not move back into the future after a zone change, until a later save links it to a re-added time again; from then on it is an ordinary dose of a kept time and is planned once under the rules above (re-link rule, Section 4.4). Implement and test this in step 5. In step 7, verify that no Android alarm is scheduled again for such a dose.

Use Room transactions to serialize validation with changes to the dose, reminder plan, and item. Treat stale and repeated requests as no-ops; a repeated tap on an action that was already processed needs no message. If a dose action's write actually fails (for example, the disk is full), the transaction rolls back, the dose and stock stay unchanged, and the screen shows the brief, non-blocking save error (WIREFRAMES.md, User-facing texts). Include stable dose ID and an action revision in notification intents. Validate notification versions and current eligibility at action time so old intents cannot mutate a newly pending dose after Undo. A snoozed notification posting after midnight has only Taken and Skip. A notification initially posted before midnight may still expose an old action until it is refreshed, so the receiver must reject snooze once the original date has passed.

### 6.1 Errors and unavailable states

The texts are in [WIREFRAMES.md](WIREFRAMES.md#user-facing-texts).

| Situation | Behaviour | Criteria |
|---|---|---|
| Invalid form value | Field error; the draft is kept | 1.1.3, 4.1.1 |
| A write fails (dose action, count, reminders switch) | Roll back, keep the old state, show the save error | 2.3.8 |
| A reconciliation pass cannot write | Keep saved data, show the schedule error with **Retry** | — |
| Stale or repeated action | No change and no message | 3.2.6 |
| Notifications blocked | Notice with **Open settings** where reminders are on; suffix on snooze message and card line | 2.3.3, 3.2.9 |
| Permission request unanswered | Keep a Low stock event pending (Section 7) | 4.4.1 |
| Exact alarm access missing | Inexact alarm; no message | — |
| Delivery more than 60 minutes late or during downtime | No notification; the dose shows as Overdue | 2.3.7 |
| Leaving a changed form | Discard confirmation | 1.3.2 |
| No data or no search result | Empty state of the screen | 1.2.4 |

**Known limitation (v0.1.0, read from the code, not tested).** A failed write while saving an item in Add Item or Edit Item, or while deleting an item, is not handled: no message is shown and the error can close the app. No criterion defines this case.

## 7. Supply and low stock

Use a single stock update command for the count field in Item Details and Refills. On a committed manual count update, increment manualCountRevision even when the user explicitly saves the same count. Editing an unrelated field or toggling tracking without editing the count leaves the revision unchanged. Tracking off hides the item from Refills and preserves the count and threshold. Re-enabling preloads both values. Undo can restore the preserved count while tracking is off. Undo preserves every manual count update made after the original response.

Evaluate `trackingEnabled && hasSchedule && remainingCount <= lowStockThreshold` before and after the entire transaction. Dispatch one low stock notification for a false-to-true transition if Android permits posting. Apply this to item creation, schedule edits, count or threshold changes, tracking changes, dose responses and Undo. Treat new items as initially ineligible. A notification blocked by permissions is never replayed simply because permission changed. Exception: while Dosely's own notification permission request, started by the save that created the event, is still unanswered, keep the event pending instead of marking it blocked. When the user grants the permission, re-check the item's current state and post exactly one notification if it still qualifies as Low stock, otherwise discard the event. When the user denies it, mark the event blocked and never post it. Scheduled items with tracked count zero still appear in Today with **Out of stock** and retain dose actions and enabled reminders. Show tracked unscheduled items in Refills under **No schedule** with their count and edit action.

Use a durable pending event and a stable notification ID per transition if stock notification dispatch can be interrupted. Mark blocked events complete and make retries idempotent. Persist notification intent before the transaction commits. Perform Android operations after commit, and reconcile from stored state on the next entry point if an operation was interrupted.

**Decision: re-check a pending Low stock event before posting.** Before posting a pending stock alert event, check in the same transaction that the item still exists and still qualifies as Low stock. If it no longer qualifies, for example because Undo restored the dose, discard the event without posting it. A later false-to-true transition records a new event as usual.

**Decision: withdraw a Low stock notification when Undo ends Low stock.** A false-to-true transition posts one notification right after commit, as usual. If Undo (or any later change) takes the item out of Low stock, record a platform cancellation for that item's Low stock notification in the same transaction and remove the notification after commit; if its event is still pending, discard the event so it is never posted. A later false-to-true transition posts exactly one new notification. Example at threshold 3: 4 → Taken → 3 posts one notification immediately; Undo back to 4 removes it, or discards the event if it was not posted yet; the next Taken to 3 posts exactly one new notification. Implement and test both cases, Undo before posting and Undo after posting, in step 7.

## 8. Android alarms and notifications

- Use one-shot AlarmManager alarms for reminder plans. Use an exact alarm when permitted and an inexact best-effort alarm when exact scheduling is unavailable. Catch permission changes between capability check and scheduling. Use explicit, immutable PendingIntents with distinct identities for each dose and plan revision. Cancel using the same identity.
- Use a BroadcastReceiver for alarm delivery, notification actions, and restoring future reminder plans after boot. Also reconcile scheduled work when the zone or device time changes, when alarm access is granted, and when the app becomes active. At reboot rebuild alarms for future scheduled doses and unexpired snoozes from persisted plans. Expire reminder plans due during downtime without replaying them (state `PROCESSED`, no notification, Section 4.4). Android sends no broadcast when the user revokes exact alarm access; it stops the app and cancels its exact alarms. Re-arm current plans as inexact alarms on the next reconciliation pass after the revocation, that is when the app becomes active again or the maintenance alarm runs. A reconciliation pass must leave an already armed, current alarm valid long enough for an ordinary delayed Android callback on a running device.
- In the alarm receiver, validate the persisted plan, matching revision, dose eligibility and notification permission before posting. Process each plan once. After a successful dose response, dismiss or cancel only that dose's notifications and plans. After deletion, cancel every notification and reminder tied to the deleted item. Stale callbacks for deleted records exit without a write.
- Create separate channels for dose reminders and low stock. Post them in separate notification groups as well, so opening or dismissing the dose reminder group never removes a Low stock notification. Request the Android notification runtime permission where applicable. When application notifications are blocked and Dose reminders is enabled, show the blocked-notifications notice with its settings action below the setting, on Item Details and in the Add and Edit form (the same notice, shown only while the setting is on). Refresh permission state on return from settings. If exact alarm access is unavailable, the reminder may be delayed by Android. The in-app schedule, response recording and stock remain usable.
- **Current behaviour: notification permission (v0.1.0, read from the code).** On Android 13 and later, while the permission is not granted, the app requests it after a successful save in Add Item or Edit Item if the item can notify: it has dose times with reminders on, or supply tracking is on. Android decides whether the dialog is actually shown. No other action requests it. Among the requirements, only AC 2.3.8 (the switch in Item Details, not implemented) asks for a request; no criterion fixes the request after a save. Steps 14–19 do not change the save behaviour.
- **Current behaviour: exact alarm access.** The manifest declares `SCHEDULE_EXACT_ALARM`, not `USE_EXACT_ALARM`. The app neither prompts for the access nor opens its system setting. It arms an exact alarm when Android allows it (always below Android 12) and an inexact one otherwise, and `ExactAlarmPermissionReceiver` re-arms current reminders when the access is granted. A new install on Android 14 or later usually does not have the access, so reminders stay inexact until the user allows **Alarms & reminders**. No criterion requires a prompt.
- **Current behaviour: a disabled notification channel.** Delivery checks both the app-level setting and the channel (`canPostDoseReminders`, `canPostLowStock`), so a disabled channel blocks that kind of notification. The notice of AC 2.3.3 and the suffix of AC 3.2.9 check only the app-level setting (`notificationsEnabled`): with only the dose reminder channel off, nothing is delivered and neither appears. This is a decided MVP limitation (SPEC section 7); add no channel detection.
- **Decision: fix the delayed removal of an empty group summary (step 13).** After the last notification of a group is cancelled, the summary of that group (`summary:dose`, `summary:stock`) must go too, so no empty group stays in the shade. **Mechanism of the defect:** `cancelNotification` removed the summary only if `activeNotifications`, read right after `cancel()`, listed no child. Android applies a cancel asynchronously, so the child just cancelled could still be listed, the group looked non-empty and the summary stayed. With several cancellations in one pass (deleting an item, turning reminders off, Taken or Skip for several doses) the same holds for every child but the last. **Fix:** (1) `AndroidReminderPlatform` remembers every tag it cancelled or posted during the last 30 seconds (`RecentNotificationTracker`). When it checks whether a group still has a child, every tag cancelled in that time counts as gone, not only the last one, and every tag posted in that time counts as present, so a child posted a moment ago keeps its summary. (2) `ReminderPlatform.removeEmptyGroupSummaries()` runs at the start of every `ReminderCoordinator.sync()` pass (app start, resume, time or zone change, maintenance alarm, after every command), so a summary that was missed anyway is removed by the next pass. A summary with a remaining child is never removed. **Tests:** `RecentNotificationTrackerTest` (JVM), four `ReminderCoordinatorTest` cases (single cancel, several cancels in one pass, an orphan summary removed by the next pass, a summary with a remaining child kept) and four `AndroidReminderPlatformTest` cases against the real `NotificationManager` (single cancel and three cancels in a row in the Low stock group, a single cancel in the dose reminder group, the sweep keeping a summary with a child). The device evidence for this fix and its limits are recorded in Section 9.3.
- **Decision: a 60-minute grace period for past PENDING plans (step 9).** Android may deliver an armed alarm, especially an inexact one, up to an hour after its trigger time. So a `PENDING` plan whose time has passed, scheduled or snoozed, is handled by how far now is past its `due_at`:
  - Up to and including 60 minutes after `due_at`, the plan stays `PENDING` and an alarm already armed for it is left alone. If that alarm fires within this period, the reminder is posted as usual; exactly 60 minutes after `due_at` still posts.
  - More than 60 minutes after `due_at`, any reconciliation pass closes the plan as `PROCESSED` without a notification and records the cancellation of its alarm. A delivery callback that arrives later than that also closes the plan as `PROCESSED` and posts nothing. This includes callbacks that Android fires at once after the device time is moved forward (`ACTION_TIME_CHANGED`).
  - An alarm is never armed again for a plan whose time has passed, also within the grace period. A plan whose alarm was cancelled, for example when exact alarm access was revoked, is therefore not delivered late; it closes once the grace period ends.
  - The grace period does not apply in two cases. A scheduled plan that a zone change moves into the past expires at once (Section 4.4). A plan whose time passed while the device was turned off expires at once after a restart (step 11, AC 2.3.7). A snoozed plan keeps its original absolute delivery instant across a zone change, so the grace period counts from that instant.
  - The dose itself is unaffected: it stays Pending and shows as Overdue in Today with its usual actions. The schema does not change. An alarm delivered after the grace period therefore shows no notification, and the dose stays available as Overdue under the Today rules.
  - The boundary is kept as decided: there is no extra margin for an inexact alarm delivered at the very end of Android's window. Such an alarm can arrive a few milliseconds after 60 minutes and is then dropped; this is accepted.
  - **Accepted deviation: closing a plan after the grace period is its own transaction.** Unlike the other reconciliation work, which runs in one Room transaction with the Retry message, the closing in `ReminderCoordinator.sync` runs in a separate transaction. If its write fails, for example because the disk is full, the error is logged, no Retry message is shown, and the closing is repeated on the next pass. Nothing is lost meanwhile: the plan stays `PENDING`, is never armed again, and a late callback is closed as expired.
  - Known limitation, tracked: plans closed after the clock was moved forward are not restored if the clock is later moved back.
- **Restoration after a restart (step 11).** Dosely restores reminders after the first unlock of the device, because the receiver is not direct-boot aware and Room is in credential-protected storage. At that point it expires every `PENDING` plan that is already due, as `PROCESSED` without a notification, even if its time came after the device was turned on and before it was unlocked. Such a reminder is not shown afterwards, and its dose shows as Overdue under the Today rules.
- **Force-stopped app (step 11).** If the user force-stops Dosely, Android does not deliver `BOOT_COMPLETED` to it after a restart. Its alarms are restored only when the user opens the app by hand; that pass also runs the reconciliation.
- Run each reconciliation pass in one Room transaction. If a pass cannot write, for example because the disk is full, roll back, keep the app open with the saved data unchanged, and show a brief error with **Retry**. Retry also on the next resume. Clear the error after the next successful pass.
- Exclude the app's local data from cloud backup and keep the core workflow offline. Keep notifications dismissible. Keep the default private lock screen visibility, so the phone's settings decide whether the item name is shown; add no override. A notification tap can open Today and identify the original dose.
- Android references for implementation: [Schedule alarms](https://developer.android.com/develop/background-work/services/alarms/schedule), [Exact alarm access](https://developer.android.com/about/versions/14/changes/schedule-exact-alarms), [Notification runtime permission](https://developer.android.com/develop/ui/views/notifications/notification-permission).

## 9. Verification strategy

Use [SPEC.md](SPEC.md) as the test plan. The matrix maps each acceptance criterion to the relevant design sections, a verification scenario and its expected result.

- **Local JVM unit tests.** Use a fake clock and time zone provider for dose planning, Today and Yesterday visibility, date previews, action eligibility, the two 15-minute windows and Low stock qualification. Advance the clock directly.
- **Room integration tests on Android.** Use a fresh in-memory Room database per test for schedule reconciliation, duplicate actions, stock deductions, Undo after manual edits and low-stock transitions. Use a file-backed test database to verify closing and reopening persistence.
- **Compose UI tests on Android.** Verify navigation, form validation, search with category filters, Refills grouping and dose action visibility. Compare the main screens against [WIREFRAMES.md](WIREFRAMES.md) on an emulator or phone.
- **Android system checks on an emulator or phone.** Verify notification permission denial and recovery, reminder delivery and cancellation, actions from notifications, snooze across midnight, time zone changes and reboot recovery. Verify Low stock delivery while dose reminders are off.
- **Pending: older Android releases.** The current emulator runs API 37 only. Checks on API 26–33 remain pending until such a device or emulator image is available. They include the empty group summary removal (Section 8), notification grouping, the notification permission flow (API 33 and later only) and exact alarm behavior. Report them as pending in step 19 if they cannot be run. The MVP completion condition for API 26–33 is therefore still unmet: nothing was verified there, and only the API 37 emulator image exists.

### 9.1 Build and test commands

Run these commands from the repository root for the standard `app` module. Use the repository's configured module and task names if they differ. On macOS or Linux, use `./gradlew` in place of `.\gradlew.bat`.

| Purpose | Windows command |
|---|---|
| Build the debug APK | `.\gradlew.bat :app:assembleDebug` |
| Run local unit tests | `.\gradlew.bat :app:testDebugUnitTest` |
| Run Room and Compose tests on a connected emulator or phone | `.\gradlew.bat :app:connectedDebugAndroidTest` |

Fix failing tests and keep them enabled. Record Android checks that could not be run as pending. Complete them before marking the MVP verified.

### 9.2 Acceptance criteria and verification

| SPEC criterion | Design | Verification | Expected result | Recorded result |
|---|---|---|---|---|
| AC 1.1.1 | Sections 3–5 | Save name/category without notes or schedule. | Item appears in My Items. | Not recorded |
| AC 1.1.2 | Sections 3–5 | Save and reopen a multiline note. | Free text persists. Scheduling and supply are unaffected. | Not recorded |
| AC 1.1.3 | Sections 3–5 | Save blank or whitespace name in Add and Edit. | Both forms reject the value. | Not recorded |
| AC 1.1.4 | Sections 3–5 | Save an item in Add Item with the name of an existing item, also differing in letter case and leading or trailing whitespace. Choose **Cancel**, then save again and choose **Add anyway**. Save a name without a match. Edit an item to a name another item has. Edit one of two same-named items. | The dialog “You already have an item named ‘{name}’. Add another one?” appears only on a match (case and surrounding whitespace ignored), with **Cancel** and **Add anyway**. **Cancel** closes it and keeps the form with its values. **Add anyway** saves a new, separate item. A name without a match saves at once without the dialog. Edit never shows the dialog. Same-named items are stored and managed independently: the selected ID alone changes. Covered by `ItemManagementUiTest` (`duplicateNameDialogCancelKeepsTheFilledForm`, `duplicateNameDialogAddAnywaySavesASeparateItem`, `uniqueNameSavesImmediatelyWithoutTheDialog`, `editingToAnExistingNameSavesWithoutTheDialog`), the `requireUniqueName` tests in `ItemRepositoryTest` and `ItemNameMatchTest`. | `ItemManagementUiTest` (7.12) and `ItemNameMatchTest` (7.12 and 13.12), see 9.3; no stored result for `ItemRepositoryTest` |
| AC 1.2.1 | Sections 3–5 | Add unscheduled and reminders-off items in different categories. | All shows both. Category tabs filter correctly. | Not recorded |
| AC 1.2.2 | Sections 3–5 | Open an item with notes, schedule, reminders and supply. | Details display all saved values. | Not recorded |
| AC 1.2.3 | Sections 3–5 | Type a mixed-case substring of a name. | Matching rows update as the user types. | Not recorded |
| AC 1.2.4 | Sections 3–5 | Search within a category, clear the query and search for an absent name. | Category stays selected. Empty result shows No matching items. | Not recorded |
| AC 1.2.5 | Section 3 | Inspect scheduled and unscheduled items, with reminders and supply tracking on and off, and with and without notes. | Each row shows the name, category and next time or **No schedule**, with the correct icons and remaining dose count for each state. Selecting a row opens Item Details. | Not recorded |
| AC 1.3.1 | Sections 3–5 | Edit fields, clear a note and reopen the app. Open the form from each pencil and from **Add schedule**, expand another section and save. Open an item with supply tracking on and off. | The form is prefilled with only the requested section expanded; others can be expanded. **Add schedule** replaces the schedule pencil without a schedule. The supply pencil is always offered, **Update count** only with tracking on. Saving returns to Item Details and the values persist. | Extended 13.12, not implemented |
| AC 1.3.2 | Sections 3 and 5 | Leave a changed and an unchanged Add and Edit form with the back arrow, system Back and **Cancel**. Also expand sections only, and change a value and restore it. | The dialog appears only for a real change. **Keep editing** keeps the values, **Discard** saves nothing. | Not implemented |
| AC 1.4.1 | Sections 3–5 | Cancel deletion, then confirm. | Cancel preserves item. Confirm removes dependent rows and reminders. | Not recorded |
| AC 2.1.1 | Sections 3–4 | Add 22:00, then 06:00, save, and try a duplicate time. Check the order in the form and in Item Details. | Two daily occurrences, listed 06:00 before 22:00 already in the form before saving. Duplicate blocked. | Extended 13.12, not implemented |
| AC 2.1.2 | Sections 3–4 | Save a tracked item without a schedule. Also remove a schedule after a dose has elapsed. | My Items and No schedule show the unscheduled item. It creates no new doses or previews. The eligible elapsed dose stays visible and the stock count remains editable. | Not recorded |
| AC 2.1.3 | Sections 3–4 | Save 08:00 and 20:00 at 14:00. | Only 20:00 today. Both appear tomorrow. | Not recorded |
| AC 2.2.1 | Sections 4 and 8 | Edit times after one slot elapsed and another was answered early. | Preserve both and update affected future pending doses and reminders. Count stays as saved. | Not recorded |
| AC 2.2.2 | Sections 4 and 8 | Remove the last time while a dose is snoozed. | Cancel all pending plans. Preserve eligible old rows and move supply to No schedule. | Not recorded |
| AC 2.3.1 | Section 8 | Enable reminders with required permissions. Schedule two test doses. | Each occurrence delivers its own alert. | Not recorded |
| AC 2.3.2 | Section 8 | Turn reminders off with ordinary and snoozed plans present. | Both are cancelled. Today still lists the doses. | Not recorded |
| AC 2.3.3 | Section 8 | Disable app notifications and open an item with reminders on, on Item Details and in the Edit and Add form (Dose reminders switch on). Switch the setting off. Return from settings with notifications allowed. | **Notifications are turned off** and **Open settings** show below the setting on both screens while notifications are disabled and the setting is on, and are hidden otherwise. **Open settings** opens Dosely's Android notification settings. Dose and action availability stay correct. | Not recorded |
| AC 2.3.4 | Section 8 | Create a first schedule, switch reminders off and edit the times. | First creation defaults on. An edit preserves off. | Not recorded |
| AC 2.3.5 | Section 8 | Change the device zone with future reminders scheduled. | Future alarms follow the saved local wall-clock times in the new zone. Today shows the time zone notice once and it disappears on its own. | Not recorded |
| AC 2.3.6 | Section 8 | Reboot with a future ordinary reminder and an unexpired snooze. | Both are restored from Room without reconfiguration. | Not recorded |
| AC 2.3.7 | Section 8 | Reboot after ordinary and snoozed deadlines passed during downtime. | Expired alerts are skipped. Eligible unanswered rows show Overdue. | Not recorded |
| AC 2.3.8 | Sections 3, 5, 6 and 8 | Switch reminders off and on in Item Details with a scheduled and a snoozed plan, with notifications blocked, with the permission unanswered and with a failing write. Also open an item without a schedule. | Saved at once with the same effect as the form switch. The switch shows **On** or **Off**, and switching on does not restore a cancelled snooze. Switching on without the notification permission asks for it; the notice shows while notifications are disabled. A failed write keeps the old state and shows the error. Without a schedule there is no switch. | Not implemented |
| AC 3.1.1 | Sections 3–4 | Open Today with unsorted doses and reminders-off items. | Today opens on the current date and shows all in scheduled-time order. | Not recorded |
| AC 3.1.2 | Sections 3–4 | Select each of the next five dates, then Today. With a fake clock, keep the screen open across midnight three times: with Today selected, with Tomorrow selected and with the fifth date selected. | Each preview shows that day's schedule without actions. The title and date below it follow AC 3.1.2 (**Today**, **Tomorrow**, then the weekday name). After midnight, Today selected moves to the new current day; the selected Tomorrow date stays selected and is shown as **Today** with its dose actions and the Yesterday section; the fifth date stays selected as a read-only preview titled by its weekday. The bottom tab stays **Today**. | Extended 13.12, not implemented |
| AC 3.1.3 | Sections 3–4 | Advance beyond a Pending dose's time. | Overdue appears. Stored state stays Pending. | Not recorded |
| AC 3.1.4 | Sections 3–4 | Cross midnight with two unanswered doses. Answer one the next day and cross midnight again. | Yesterday shows original times. Answered row stays through that day. Unanswered row later disappears with Pending and supply unchanged. | Not recorded |
| AC 3.1.5 | Sections 3–4 | Use a scheduled item with tracked count zero. | Dose shows Out of stock and keeps its enabled reminder. | Not recorded |
| AC 3.2.1 | Sections 4, 6 and 8 | Take one dose and skip another from supported actions. Reopen app. | Taken and Missed persist and corresponding alarms are cancelled. | Not recorded |
| AC 3.2.2 | Sections 4, 6 and 8 | Inspect the dose before its time. Advance to its scheduled time and snooze twice. | Taken and Skip are available early. Remind later becomes available at the due instant if reminders are enabled and a schedule exists. Only the replacement alarm is planned for 15 minutes after the last action. The dose stays Pending. | Not recorded |
| AC 3.2.3 | Sections 4, 6 and 8 | Inspect pending rows with reminders off or schedule removed and an after-midnight snoozed alert. | Eligible actions are Taken and Skip. | Not recorded |
| AC 3.2.4 | Sections 4, 6 and 8 | Snooze at 23:50, then respond at 00:05. | Action targets the old date and leaves the new day's doses alone. | Not recorded |
| AC 3.2.5 | Sections 4, 6 and 8 | Swipe away a notification. | Dose stays Pending and count is unchanged. | Not recorded |
| AC 3.2.6 | Sections 4, 6 and 8 | Skip the 06:00 dose with another due at 22:00. | Later time, response state and reminder remain intact. | Not recorded |
| AC 3.2.7 | Sections 4, 6 and 8 | Respond from a notification before midnight and restart. Also test a response just before Yesterday expires. | Undo remains through its full 15-minute window and then disappears. | Not recorded |
| AC 3.2.8 | Sections 4, 6 and 8 | Undo within the window, after expiry, in an otherwise expired display row, after midnight for a previous-day dose, and after a zone change moves the dose to tomorrow. | Only the valid command restores Pending. Old alarm stays cancelled. No-longer-eligible row disappears immediately. An undone previous-day dose shows under Yesterday as Overdue. A dose moved to a future day has no Undo. | Not recorded |
| AC 3.2.9 | Sections 3, 5, 6 and 8 | Snooze twice from Today and once from a notification, with notifications allowed and blocked, in 12-hour and 24-hour format. Switch tabs and restart. Change the permission in system settings and return. Answer and then **Undo**, turn reminders off, remove the schedule, pass the time. | Message and card line as in WIREFRAMES, updated on each snooze and removed in each listed case; **Undo** does not bring the line back, and the suffix follows the current permission after returning from settings. | Not implemented |
| AC 4.1.1 | Sections 3–4 and 7 | Enter zero, a negative, a fraction and an oversized integer. | Valid nonnegative integers save. Invalid input is rejected. | Not recorded |
| AC 4.1.2 | Sections 3–4 and 7 | Disable tracked supply. | Item disappears from Refills and stays in My Items. | Not recorded |
| AC 4.1.3 | Sections 3–4 and 7 | Add a plain item, then enable tracking for it without scheduling. | Tracking defaults off. Unscheduled tracking works. | Not recorded |
| AC 4.1.4 | Sections 3–4 and 7 | Disable and re-enable tracking after saving count and threshold. | Both values are prefilled. | Not recorded |
| AC 4.2.1 | Sections 3 and 7 | Use tracked scheduled items below, at and above threshold plus an unscheduled item. | Correct group order and zero badge scoped to Low stock. | Not recorded |
| AC 4.2.2 | Sections 3 and 7 | Mix zero and positive counts within groups. | Counts sort ascending, with zero first in Low stock. | Not recorded |
| AC 4.2.3 | Sections 3 and 7 | Edit both count entry points in turn and reopen the app. | Views share the saved value and dose statuses stay unchanged. | Not recorded |
| AC 4.2.4 | Sections 3 and 7 | Inspect Low stock at positive and zero counts, including with large text. | Low counts are highlighted and zero has a visible Out of stock label. | Not recorded |
| AC 4.3.1 | Sections 6–7 | Send simultaneous Taken commands, test tracking off, then take at zero. | One positive deduction at most. Disabled and zero counts are unchanged. | Not recorded |
| AC 4.3.2 | Sections 6–7 | Skip, snooze and dismiss on tracked items. | No count changes. | Not recorded |
| AC 4.3.3 | Sections 6–7 | Undo actual deductions, Skip, zero-count Taken and Taken followed by manual save or tracking toggle. | Only eligible deductions restore one. Manual save wins. Undo can restore preserved stock while tracking is off. | Not recorded |
| AC 4.4.1 | Sections 7–8 | Enter Low stock with dose reminders off, then repeat with Android notifications blocked. | First transition alerts when permitted. A blocked event is not replayed. | Not recorded |
| AC 4.4.2 | Sections 7–8 | Cross threshold via count, adding a schedule and raising threshold. | Each new qualification produces one alert. | Not recorded |
| AC 4.4.3 | Sections 7–8 | Move within Low stock, reach zero at thresholds 3 and 0, and leave/re-enter Low stock. | No repeats in the same interval. A new qualification can alert again. | Not recorded |

Accessibility and privacy requirements from SPEC.md section 5:

| Requirement | Verification | Recorded result |
|---|---|---|
| ACC-1 | Today, Item Details and both forms at 200% font size on a narrow phone. | Not implemented |
| ACC-2 | Inspect icon-only controls with Compose semantics tests and TalkBack. | Not implemented |
| ACC-3 | Complete the four actions with TalkBack on an emulator or phone. | Not implemented |
| Touch targets and text states | Measure targets (at least 48 dp) in the running app; check states without colour. | Not recorded |
| Lock screen | On a device with a screen lock, compare the notification with sensitive content shown and hidden in the phone's settings. | Not recorded |
| Backup exclusion | Inspect the manifest rules; test a device transfer if possible. | Not recorded |

A design image is not evidence for any of these.

### 9.3 Verification record

Add one row per run with the date, the commit or build, the method and the result. Do not record a result that was not observed.

| Date | Commit or build | Method | Result |
|---|---|---|---|
| 2026-12-07 01:58 | Not recorded (before commit `f2666de` of 12:37 that day) | `:app:testDebugUnitTest`, result files under `app/build` (not in Git) | 115 tests, 0 failures |
| 2026-12-07 02:44 | Not recorded (before commit `f2666de`) | Instrumented `ItemManagementUiTest` on an API 37 emulator, result files under `app/build` (not in Git) | 23 tests, 0 failures. No stored results for the other instrumented tests were found. |
| 2026-12-13 | Debug APK built 2026-12-07 01:58 from the code now in Git; tests not rerun | Manual walkthrough on an API 37 emulator: Today, My Items, Item Details, forms, Refills | Observations for the UX changes of 2026-12-13; no acceptance criterion was formally checked |
| 2026-12-13 | `cb06302` (application code unchanged since `f2666de`) | `:app:assembleDebug` and `:app:testDebugUnitTest --rerun`; inspection that the main code of steps 1–11 is present. Instrumented tests and device checks not run | Build succeeded; 115 unit tests, 0 failures |

**Empty group summary fix (step 13).** Device evidence (API 37 emulator, `cmd notification list` in a loop with a 50 ms sleep, about every 100 to 120 ms in practice, a Low stock notification present, the last dose reminder removed with its Taken action): with the build before the fix, 8 trials on a fresh install showed no leftover summary after 14 seconds, but 2 of 8 showed an empty `summary:dose` for a short time: one sample in trial 2 and about 3.0 seconds in trial 5, until a later pass removed it. The first run of step 13 saw leftovers in 3 of 7 trials and the independent verifier in 0 of 7. The original problem of a summary that stays for minutes could not be reproduced again; only the short transient window above was seen, so the race is real but narrow. 7 further trials under CPU load showed no summary at all (see the limit below). After the fix, 8 trials showed no empty summary and no leftover. The independent verifier then ran 6 trials on a fresh install with the fixed build: `summary:dose` was listed in all 6 and disappeared with its child in 6 of 6 (at most one sample, about 0.3 s, later), no summary was left after 14 seconds and `summary:stock` stayed. **Limit of that evidence:** on API 37 Android's `GroupHelper` sometimes caches (suppresses) the app's summary altogether when a group has a single dose reminder (`dumpsys notification` lists it under "Cached canceled summaries" and the summary is absent from `activeNotifications`). In the implementer's sessions after the first one, with the build before the fix as well as after it, the dose reminder summary was never listed, so those trials cannot show the removal. In the verifier's fresh session it was listed, so the removal of the dose summary was shown on the device (6 of 6). Instrumented tests named in Section 8 also cover the Low stock group, whose summary stays listed, but no result of their run is stored in this repository. The date and commit of the trials above were not recorded. The design assumes no later removal by Android. Older releases (API 26–33) were not checked (Section 9).

## 10. Implementation order

Complete and verify each step before moving on. Use Section 9.2 to select checks for the current step. Report which checks passed and which still require an Android device or emulator.

**Status on 2026-12-13.** Steps 1–11 are implemented: their main code is in the repository, the debug APK builds and the unit tests pass (Section 9.3). This does not mean that they are fully tested: most instrumented tests and device checks have no recorded result (Section 9.2). Steps 12 and 13 are verification steps and their results are only partly recorded. Steps 14–19 are not implemented.

1. **Set up the Android app shell.** Configure Jetpack Compose, the Ocean Blue light theme, and navigation between Today, My Items, and Refills. Verify that the app launches and each main tab opens.
2. **Implement Room persistence and item management.** Build the schema and repository, item creation, editing and deletion, input validation, notes, search, and category filters. Verify AC 1.x and persistence. Verify cross-screen deletion and reminder cancellation once those paths are available.
3. **Implement daily schedule planning.** Use an injectable clock and time zone provider. Generate independent occurrences for each saved time, reconcile edits and preserve eligible past and answered doses. Verify AC 2.1–2.2, including schedule removal with an elapsed dose.
4. **Build Today and its date views.** Show current-day doses, Yesterday and read-only previews for the next five calendar days. Verify chronological ordering, Overdue display and midnight rollover under AC 3.1. Verify the Out of stock badge after step 6.
5. **Implement persisted dose actions.** Add Taken, Skip, Remind later and Undo through shared commands. Verify eligibility, both 15-minute windows, Undo after reopening and a Yesterday response just before the second midnight under AC 3.2. Verify that turning dose reminders off and back on does not restore the reminder of a dose whose response was undone (Section 6). Verify the Yesterday exception: a previous-day dose answered before midnight and undone after midnight shows under Yesterday as Overdue and can be marked again. Verify that after a zone change moves an answered dose's date to tomorrow, the dose is gone from the main Today, shows in tomorrow's preview with its recorded status and no actions, and that Undo is unavailable and rejected even though its original window is still open (Section 4.4). Verify that a failed action write leaves the dose unchanged and shows the brief “Your change wasn't saved. Try again.” message (Section 6).
6. **Implement supply tracking and Refills.** Add grouping, sorting, manual count edits, the Out of stock badge and transactional stock effects. Verify duplicate actions, Undo after manual edits or tracking toggles and Low stock transitions under AC 4.x. Evaluate and verify Low stock transitions caused by Taken and by Undo (Section 7).
7. **Connect Android alarms and notifications.** Wire AlarmManager, channels, permissions and receivers to the shared commands. Verify delivery, cancellation, notification actions and Low stock delivery while dose reminders are off. Verify that no Android alarm is scheduled again for a dose whose response was undone, even after dose reminders are turned off and back on (Section 6). Cancel the Android alarm and posted notification when Taken or Skip cancels a plan, recording platform cancellations as Section 4.2 describes, and pass and check the plan revision for notification actions so stale ones are rejected. Before posting a pending Low stock event, re-check that the item still qualifies and discard the event if it does not; when Undo takes an item out of Low stock, remove its posted Low stock notification or discard its pending event. Test at threshold 3: 4 → 3 posts one notification at once; Undo to 4 before posting leaves nothing posted, and Undo after posting removes the shown notification; each following drop to 3 posts exactly one new notification (Section 7). Verify that a Low stock event created while the first permission request is unanswered posts exactly one notification after the user grants it (if the item still qualifies) and none after denial. Verify that after a successful Taken no notification for that dose stays visible or appears later, and that a stale Remind later from a notification (for example, after reminders were turned off) arms no alarm and keeps Taken and Skip in the shown notification while they are still valid.
8. **Reconcile reminders after a time zone change.** In the data layer, re-resolve future pending occurrences and scheduled reminder plans against the new zone (Section 4.4). Expire a scheduled plan whose new local time has already passed (state `PROCESSED`, no notification, Section 4.4), so it is neither delivered late nor left PENDING in Room. A snoozed plan keeps its original absolute instant. Mark a dose that the zone change moves into the past with `zone_displaced = 1`. Only such a dose can return to the future in a later zone change; when it does, plan its reminder again with a new plan revision if it is still eligible (Section 4.4). Add schema version 2 with the migration in Section 4.2; this is the only schema change of this step. Run this reconciliation also while the app stays open and the local date does not change. Leave other past PENDING plans unchanged; step 9 adds the general 60-minute grace rule (Section 8). Verify with Room and coordinator tests using the injected clock and zone:
   - a zone change without a date change;
   - a scheduled plan moved into the past expires as `PROCESSED` without a notification;
   - a snoozed plan keeps its instant;
   - a round trip: the plan expires in the first zone change, and after the change back it is `PENDING` again with a higher plan revision and an armed alarm, while a callback or notification action carrying the old revision is rejected;
   - a delivered but unanswered dose moved back into the future gets one new reminder that replaces its earlier notification;
   - an answered dose, an item with reminders off and an item without a schedule get no new plan after the round trip, and a dose answered with Taken or Skip and then undone keeps its cancelled reminder: Undo never restores it. A `CANCELLED` plan of a dose that never had a recorded response can be planned again when the dose meets the conditions in Section 4.4;
   - a return to the original zone moves a displaced dose back to its original time, sets `zone_displaced` back to 0 and arms its reminder with a new revision;
   - several zone changes in a row: A → B → C → A where the dose stays in the past in B and C and returns only in A, and A → B → C where it returns already in C;
   - a dose that was Overdue before the first zone change stays Overdue at its stored time after A → B → A, even when a new zone puts its local time in the future, and keeps `zone_displaced = 0`;
   - a displaced dose of an item with reminders off returns to its future time without a plan or alarm;
   - a displaced 08:00 dose whose time is removed (while 20:00 is kept, or as the last time of the item) stays at its stored past instant with `zone_displaced = 1` after the return to the original zone (orphan rule, Section 4.4) and gets no plan and no alarm, also when reminders are turned off and on while displaced, in either order with the removal; re-adding 08:00 re-links the same dose (never a second one), moves it back to its future time with flag 0 and plans it exactly once, whether the time is re-added before the return, after the return, with reminders turned on in the same save, or after a plan was cancelled; an answered and undone dose keeps its cancelled plan; the kept 20:00 dose stays planned once, and a displaced dose whose time is kept is planned exactly once after the return;
   - a displaced dose marked Taken and then undone: after the return to the original zone its future time is restored, but its cancelled reminder is not planned again;
   - a migration test that creates a version 1 database file the way an installed app has it, then opens it with the app's database builder and migration; all items, doses, plans, revisions and stock values are unchanged and every existing dose has `zone_displaced = 0`.

   No device changes are needed for this step.
9. **React to system time and alarm-access events.** Add receivers for `ACTION_TIMEZONE_CHANGED` and `ACTION_TIME_CHANGED` that run the step 8 reconciliation (Section 8). After exact alarm access is revoked, re-arm current plans as inexact alarms on the next reconciliation pass (Section 8). Apply the 60-minute grace period for past PENDING plans in every reconciliation pass and at delivery (Section 8). Verify with coordinator tests using the injected clock, for a scheduled and for a snoozed plan due at 10:00:
   - a pass at 10:59 leaves the plan `PENDING` and its armed alarm in place;
   - a pass exactly at 11:00 leaves the plan `PENDING` and does not cancel its alarm;
   - a pass at 11:01 closes it as `PROCESSED`, records the alarm cancellation and posts nothing;
   - a callback at 10:45 posts the reminder; a callback at exactly 11:00 still posts; a callback at 11:05 posts nothing and leaves the plan `PROCESSED`;
   - a past plan whose alarm was cancelled is not armed again and closes after the grace period;
   - a scheduled plan moved into the past by a zone change still expires at once, and a snoozed plan keeps its instant.

   Verify with receiver tests and on an emulator:
   - Change the zone and the device time with adb and check the armed alarms with `dumpsys alarm`.
   - After a zone change, a scheduled reminder whose new local time has already passed is not delivered, and a snoozed reminder is delivered at its original instant (Section 4.4). Wait with a time limit and match the real notification tag.
   - Revoke exact alarm access, open the app again and check that current reminders are armed as inexact alarms; grant access again and check that they are armed as exact alarms.
   - Move the device time forward past a pending reminder: by 10 minutes, the reminder is posted; by 2 hours, nothing is posted and the plan is `PROCESSED`.

   Restore the emulator's zone, automatic time and alarm access afterwards.
10. **Show the time zone change notice.** Store the last observed zone ID in an app preference outside Room and set a pending-notice flag when a reconciliation entry point sees a different zone (Section 4.4). Show the one-time snackbar on Today. Verify with UI tests that it shows once after a zone change, disappears on its own, does not block the app and does not appear on first launch. Check it once on an emulator.
11. **Restore reminders after a restart.** Add a `BOOT_COMPLETED` receiver that restores future scheduled reminders, unexpired snoozes and the midnight maintenance alarm from Room (Section 8). Expire plans due during downtime without delivering them (state `PROCESSED`, Section 4.4). Their unanswered doses show as Overdue according to the Today display rules, so a dose from before yesterday does not appear (Section 4.4, AC 2.3.6, 2.3.7). Verify with a coordinator test that simulates a start after downtime, and on an emulator with `adb reboot`: a future reminder and an unexpired snooze are restored, and a reminder that passed during downtime is not delivered.
12. **Verify midnight and reminder behavior on a device.** On an emulator or phone, verify that a snooze at 23:50 notifies at 00:05 for the original occurrence, shown under Yesterday (AC 3.2.4). Verify two doses delivered in quick succession, each with its own notification. Complete the remaining device checks under AC 2.3, 3.2 and 4.4. Restore the device's automatic time and zone afterwards.
13. **Run final acceptance verification.** Check the 50 criteria that SPEC.md had at this step using the matrix. Run the automated tests and Android device checks before marking the MVP complete. Report the checks pending on older Android releases (Section 9). The open finding on empty notification summaries is decided: fixed (Section 8).

Steps 14–19 cover the changes approved on 2026-12-13. None is implemented yet. Each step includes its tests and keeps the existing tests passing. A step is done when the criteria and requirements it names pass by an automated test or a device check recorded in Section 9.3 and, for screen changes, the screens have been compared with the mockups in [WIREFRAMES.md](WIREFRAMES.md) on an emulator or device. Report a check that could not be run as pending. With `/implement`, the orchestrator writes the verifier's results into Section 9.3 after verification, and that record goes into the step's final commit; the implementer does not edit Sections 9.2 and 9.3 (`.claude/skills/implement/SKILL.md`, Step 4).

**Files** names the main files of a step. Paths without a folder prefix are under `app/src/main/java/com/dosely/app/`; **Tests** are under `app/src/androidTest/java/com/dosely/app/` unless they start with `test:`, which means `app/src/test/java/com/dosely/app/`. A step may also change other files that it directly needs; name them in the report.

14. **Rework Item Details.** Apply the card styles of Section 3.2, one pencil per card, **Add schedule** without a schedule, **Update count** only with tracking on, Delete item at the bottom; remove the three bottom edit buttons. The form expands only the requested section (the current code always expands Basic information as well). Add the reminders switch and its command (AC 1.3.1, 2.3.8).
    - **Files:** `ui/items/ItemDetailsScreen.kt`, `ui/items/ItemDetailsViewModel.kt`, `ui/items/ItemFormViewModel.kt`, `ui/DoselyApp.kt`, `ui/theme/Color.kt`, `ui/theme/Theme.kt`, `data/ItemRepository.kt`.
    - **Tests:** `ui/ItemManagementUiTest.kt`, `ui/ItemFormViewModelTest.kt`, `ui/NotificationsOffNoticeUiTest.kt`, `data/ItemRepositoryTest.kt`, `data/ScheduleSyncTest.kt`.
15. **Form order and discard confirmation.** Keep time rows sorted as they are added. Compare the draft with its opening state and ask before discarding on the back arrow, system Back and **Cancel** (AC 2.1.1, 1.3.2).
    - **Files:** `ui/items/ItemFormViewModel.kt`, `ui/items/ItemFormScreen.kt`, `ui/DoselyApp.kt`, `domain/ItemForm.kt`.
    - **Tests:** `ui/ItemFormViewModelTest.kt`, `ui/ItemManagementUiTest.kt`, `test:domain/ItemFormValidatorTest.kt`.
16. **Rework the Today header and cards.** Day title and date, status labels, red Overdue border, action hierarchy, unchanged eligibility rules (AC 3.1.2). The date strip stays as it is.
    - **Files:** `ui/today/TodayScreen.kt`, `ui/today/TodayViewModel.kt`, `ui/theme/Color.kt`, `ui/theme/Theme.kt`.
    - **Tests:** `ui/TodayUiTest.kt`, `ui/DoseActionsUiTest.kt`, `test:domain/TodayProjectorTest.kt`, `test:ui/theme/OceanBlueThemeTest.kt`.
17. **Remind later confirmation.** Snackbar and card line from the snoozed plan, the blocked-notifications variants, refresh when the time passes, after restart and after returning from settings (AC 3.2.9).
    - **Files:** `ui/today/TodayScreen.kt`, `ui/today/TodayViewModel.kt`, `ui/DoselyApp.kt`, `domain/TodayProjection.kt`, `data/DoseRepository.kt`, `data/DoseDao.kt`.
    - **Tests:** `ui/TodayUiTest.kt`, `ui/DoseActionsUiTest.kt`, `data/TodayOccurrencesQueryTest.kt`, `test:domain/TodayProjectorTest.kt`.
18. **Accessibility.** Check and fix ACC-1 to ACC-3 and the touch targets on Today, Item Details and both forms.
    - **Files:** `ui/today/TodayScreen.kt`, `ui/items/ItemDetailsScreen.kt`, `ui/items/ItemFormScreen.kt`, `ui/components/`.
    - **Tests:** `ui/TodayUiTest.kt`, `ui/ItemManagementUiTest.kt`; TalkBack and 200% font size by hand (Section 9.2).
19. **Final verification.** Run unit and instrumented tests, check all 53 criteria and the requirements of Section 9.2, including the lock screen check. The orchestrator records each result with date and commit in Sections 9.3 and 9.2.
    - **Files:** no application file unless a check fails. Update the status sentences of [DESIGN.md](DESIGN.md) Section 10, the status statements in [SPEC.md](SPEC.md) and [README.md](README.md), and the not-implemented note and **New** markers in [WIREFRAMES.md](WIREFRAMES.md).
    - **Tests:** all tests under `app/src/test/` and `app/src/androidTest/`.

Scope follows [PROJECT.md](PROJECT.md) and [SPEC.md](SPEC.md). The MVP is an English-language, offline Android app with local storage.

## 11. Risks and accepted trade-offs

| Condition | Design response |
|---|---|
| Android restricts or delays alarms | Keep the local timeline and stock available. Validate persisted state before posting and use the permission flows in Section 8. |
| A reconciliation pass cannot write to Room | Roll back the transaction, keep the app open with the saved data unchanged, show a brief error with **Retry**, and retry on the next resume (Section 8). |
| A process stops between a Room commit and an Android operation | Reconcile persisted pending work with stable identities. Reject stale actions by checking the dose and plan revisions. |
| The local clock moves or daylight saving changes | Re-resolve future wall-clock times. Store snooze and Undo deadlines as instants. Test overlap and gap behavior with an injected zone provider. |
| The device is powered off at delivery time | Restore future reminders and unexpired snoozes. Surface eligible unanswered doses through Today and Yesterday. |

**After the MVP:** check on a real phone how reliably inexact reminders are delivered when exact alarm access is not granted. The MVP checks ran only on an emulator (API 37), where inexact windows were seen from about 8 to 11 minutes up to +1 h for reminders armed far ahead. Real devices with battery optimization and vendor restrictions may delay them more, and a delivery after the 60-minute grace period is dropped (Section 8). Record the measured delays, and decide then whether to request exact alarm access more prominently or to adjust the grace period.
