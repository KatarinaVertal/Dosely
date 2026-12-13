# Dosely – Initial Project Definition

## 1. What Problem Am I Solving?

People who take medications or dietary supplements need an easy way to see when their doses are due, check whether they have already taken them, and keep track of their supply, including items they are not currently taking.

## 2. Who Are My Users?

Dosely is for people who want a simple way to manage their medication and supplement routines, receive reminders, and keep track of how many doses they have left.

## 3. How Do I Want to Solve the Problem? (MVP)

Dosely will be an Android app that allows users to:

- Add, edit, and delete items. Manually assign each item to one category (Medication, Supplement, or Other).
- Add, view, edit, and remove optional notes for each item. Notes are free text for personal instructions.
- Browse, search by name, and filter items by category in **My Items**. Open an item to review or edit its details, notes, schedule, reminder settings, and supply settings. Items can be saved without a schedule.
- Set and edit one or more distinct dose times that repeat daily. Enable or disable local dose reminders for each scheduled item. When enabled, each scheduled dose has its own reminder.
- View today's scheduled doses and their statuses in chronological order in **Today**, including doses for items with reminders turned off. Preview the next few days and review unanswered doses from yesterday.
- Respond to each scheduled dose independently using **Taken** or **Skip** in **Today** or from its notification. **Skip** records the dose as **Missed**. **Remind later** snoozes a pending dose scheduled for the current day for 15 minutes, from its scheduled time on, while the item has a schedule and its reminders are enabled.
- See unanswered doses as **Overdue** once their scheduled time has passed. Dismissing a notification leaves the dose **Pending** and keeps its actions available in **Today**.
- Use **Undo** in **Today** within 15 minutes of recording **Taken** or **Skip**, whether the response was recorded in the app or from a notification.
- Optionally track an item's supply by manually entering the number of remaining doses and setting a low stock threshold. Browse and update tracked counts in **Refills** and see the same saved count in the item details.
- Automatically deduct one from the tracked supply when a scheduled dose is marked **Taken**, with no duplicate deduction for the same response. The count stops at zero. At zero, a scheduled item shows **Out of stock**, keeps its schedule and enabled reminders, and still allows the user to record a response.
- Receive a local notification when an item newly qualifies as **Low stock**. This happens when supply tracking is enabled, the item has a schedule, and its remaining count reaches or falls below its threshold or newly meets that condition after a settings change. This applies even when dose reminders are off.
- Use the app in English and store item details, categories, notes, schedules, reminder settings, dose statuses, and supply data locally on the device.

See [SPEC.md](SPEC.md) for acceptance criteria, including how snoozed reminders work across midnight, when **Undo** reverses a stock deduction, and how **Refills** groups and sorts tracked items.


## 4. What Will Not Be Included in the MVP? (Non-Goals)

- **User registration and login.** Dosely is intended for individual use on one device.
- **Cloud storage and synchronization.** Local storage supports the core features and keeps the first version simpler.
- **iOS support.** The first version focuses on Android.
- **Integration with pharmacies or healthcare providers.** Users manage their routines using information they enter themselves.
- **Medication and supplement advice.** Recommendations on what to take, how much to take, when to take it, and whether items can be taken together are outside the MVP.
- **Barcode scanning and automatic product identification.** Users enter item details manually.
- **A dedicated dose history screen, statistics, and reports.** The first version focuses on the daily schedule and recording dose responses.
- **Flexible dose schedules.** The MVP repeats the same dose times each day. A future version could support schedules such as Mondays and Wednesdays only or every other day.
- **Custom dose sizes.** A future version could let users define what counts as one dose, such as half a tablet or 5 mL. The MVP tracks supply as a count of remaining doses.
- **Individual package tracking.** The MVP stores one total count of remaining doses per item.
- **Automatic conversion of package quantities to doses.** Users enter the remaining dose count manually. A future version could calculate how many full doses a package contains based on the package quantity and the amount per dose.
- **Estimated refill dates.** The MVP uses a low stock threshold set by the user. A future version could estimate a refill date from the remaining dose count and schedule.
- **Optional package photos.** A future version could let users attach a photo to recognize an item more easily in My Items and Refills.
- **Automatic text extraction from packaging and leaflets.** A future version could prefill item details or transcribe instructions for the user to review and edit before saving.
- **Interface language switching.** The MVP uses English for screens, action labels, and notifications. A future version could let users switch between English and another language (for example Slovak).


## 5. What Technologies Do I Need?

- **Kotlin** for developing the Android app.
- **Android Studio** for building, running, and debugging the app.
- **Jetpack Compose** for building the user interface.
- **Room (SQLite)** for storing item details, categories, schedules, reminder settings, dose statuses, and supply tracking data on the device.
- **Android notification APIs and AlarmManager** for displaying local notifications and scheduling dose reminders, subject to Android system permissions and restrictions.
- **BroadcastReceiver** for automatically restoring scheduled reminders after a device restart.
- **Git and GitHub** for version control and hosting the project source code and documentation.

The core features will run on the device without a backend server or an internet connection.

## 6. Initiative, Epics, User Stories, and Tasks

### Initiative — Help users manage their daily dose routines

Help users set up a daily schedule, receive reminders, record their dose responses, and track their remaining supply. Dosely also lets users keep a digital list of medications and supplements they have at home.

### Epic 1 — Manage tracked items

#### User Story 1.1 — Add and categorize an item

As a user, I want to add an item and choose its category so that I can organize what I track.

**Tasks**

- Build an add item form with a name, a category, and optional notes.
- Let users manually choose Medication, Supplement, or Other.
- Save items locally, including items without a schedule.

#### User Story 1.2 — Browse items and view their details

As a user, I want to browse, search, and filter my items so that I can find an item and review its settings.

**Tasks**

- Build **My Items** with an **All** filter and a filter for each category.
- Include items without a schedule and items with reminders turned off.
- Show the item's name, category, notes, schedule, reminder setting, and remaining supply where applicable.
- Implement case-insensitive search by item name, supporting partial matches and working together with category filters.

#### User Story 1.3 — Edit an item

As a user, I want to edit an item's details and settings so that they reflect my current routine.

**Tasks**

- Open the edit form with the saved values.
- Let users edit the name and category and add, edit, or clear optional notes.
- Give users access to schedule, reminder, and supply settings from the item detail, with a separate edit action for each section.
- Ask before discarding unsaved changes in the add and edit forms.
- Save changes locally and update the affected views.

#### User Story 1.4 — Delete an item

As a user, I want to delete an item I no longer track so that my list stays up to date.

**Tasks**

- Ask for confirmation before deleting the item.
- Remove the item and its associated local records and update **My Items**, **Today**, and **Refills** where applicable.
- Cancel the item's pending reminders.

### Epic 2 — Set up schedules and reminders

#### User Story 2.1 — Set a daily dose schedule

As a user, I want to set one or more daily dose times for an item so that Dosely reflects my routine.

**Tasks**

- Let users save one or more distinct daily times for an item.
- Repeat the same times each day and treat each occurrence as a separate scheduled dose.
- Keep items without a schedule in **My Items** and, when supply tracking is enabled, in **Refills** under **No schedule**. These items generate no new doses. If a schedule is removed, previously scheduled doses that are preserved under AC 2.2.1 remain visible in **Today** with their applicable actions. See [SPEC.md](SPEC.md).
- Create doses only for scheduled times that have not yet passed when a new schedule is saved.

#### User Story 2.2 — Edit a daily dose schedule

As a user, I want to change or remove a schedule so that future doses reflect my current routine.

**Tasks**

- Let users add, change, or remove saved dose times.
- Clear the schedule when its last dose time is removed and keep the item in **My Items**.
- Update the affected future doses and cancel or reschedule their reminders. Preserve existing past doses and doses already marked as Taken or Missed according to the display rules defined in [SPEC.md](SPEC.md). Do not create doses retroactively.
- Reevaluate the item's stock status when its schedule is added or removed.

#### User Story 2.3 — Enable or disable dose reminders

As a user, I want to control reminders for each scheduled item so that I can choose which doses notify me.

**Tasks**

- Save the reminder setting for each item and handle Android notification permissions.
- Let users switch an item's reminders on or off directly in the item details.
- Schedule a separate local notification for each due dose when reminders are enabled.
- Cancel pending dose reminders, including snoozed reminders, when reminders are disabled. Keep the scheduled doses visible in **Today**.
- Automatically restore future dose reminders and unexpired snoozed reminders after a device restart.
- Reschedule future dose reminders when the device's time zone changes.

### Epic 3 — Track scheduled doses

#### User Story 3.1 — View today's doses and preview upcoming days

As a user, I want to see today's doses, review unanswered doses from yesterday, and preview the next few days so that I can keep track of my routine.

**Tasks**

- Open **Today** on the current day and list its doses in chronological order, including doses with reminders turned off.
- Show the item's name, scheduled time, and dose status.
- Show upcoming days as a read-only preview.
- Display pending doses past their scheduled time as **Overdue**. Show unanswered doses from yesterday in a separate section through the end of the current day.
- Show **Out of stock** for scheduled items with a tracked count of zero. Keep their doses and enabled reminders active.

#### User Story 3.2 — Respond to a scheduled dose

As a user, I want to respond to a scheduled dose from the app or its notification and undo an accidental response in the app.

**Tasks**

- Apply **Taken**, **Skip**, and **Remind later** only to the selected dose.
- Save **Taken** or **Missed** locally and cancel any pending reminder for that dose.
- Offer **Remind later** for pending doses scheduled for the current day, from their scheduled time on, while the item has a schedule and its reminders are enabled. Snooze the reminder for 15 minutes and keep only the latest snoozed reminder for that dose. Confirm the new reminder time and show it on the dose.
- Keep a reminder snoozed before midnight linked to the original dose. Offer **Taken** and **Skip** for previous-day doses, including from a snoozed notification delivered after midnight.
- Keep the dose **Pending** if the user dismisses its notification without selecting an action.
- Offer **Undo** in **Today** for 15 minutes after **Taken** or **Skip**, including responses made from notifications. Restore **Pending** without recreating a cancelled reminder.

### Epic 4 — Track supply and refills

#### User Story 4.1 — Set up supply tracking

As a user, I want to enter how many doses I have left and choose when to be warned so that I can track my supply.

**Tasks**

- Let users turn supply tracking on or off for each item.
- Save the manually entered remaining dose count and low stock threshold as nonnegative whole numbers.
- Preserve the last saved remaining dose count and low stock threshold when supply tracking is disabled and prefill these values when tracking is enabled again.

#### User Story 4.2 — View and update supply in Refills

As a user, I want to see what I need to replenish and update the remaining count after a refill.

**Tasks**

- Build **Refills** for items with supply tracking enabled.
- Apply the grouping, ordering, and stock labels defined in [SPEC.md](SPEC.md), including **Out of stock** for scheduled items at zero.
- Allow manual count updates and show the same saved count in **Refills** and the item detail.

#### User Story 4.3 — Update supply when a dose is taken

As a user, I want my remaining count to update when I record a dose as taken so that I can keep track of my supply.

**Tasks**

- Deduct one for an accepted **Taken** response when supply tracking is enabled and the count is above zero. Prevent duplicate deductions from app and notification actions.
- Keep the count at zero when **Taken** is recorded at zero. Keep the count unchanged for **Skip**, **Remind later**, and notification dismissal.
- On **Undo**, reverse an actual deduction only if the user has not manually updated the count since the response, regardless of whether supply tracking is currently enabled.

#### User Story 4.4 — Receive a low stock notification

As a user, I want a warning when an item in my routine newly qualifies as **Low stock** so that I know when to replenish it.

**Tasks**

- Reevaluate stock status when the count, threshold, schedule, or supply tracking setting changes.
- Send one local notification when an item with supply tracking and a schedule newly qualifies as **Low stock**, including when dose reminders are off.
- Suppress repeat stock notifications while the item continues to qualify, including when its count reaches zero.