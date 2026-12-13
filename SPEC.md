# Dosely — Requirements Specification

This document specifies the Android MVP described in [PROJECT.md](PROJECT.md). Feature IDs match the user story numbers in [PROJECT.md](PROJECT.md).

This document defines behaviour and when a message appears. The exact English interface texts are listed in [WIREFRAMES.md](WIREFRAMES.md#user-facing-texts); texts quoted here must match that table.

Requirements added on 2026-12-13 are not implemented yet: AC 1.3.2, 2.3.8 and 3.2.9, the additions to AC 1.3.1, 2.1.1 and 3.1.2, and ACC-1 to ACC-3. Status is tracked in [DESIGN.md](DESIGN.md) section 9.

## 1. Problem

People who take medications or dietary supplements may forget when a dose is due or be unsure whether they have already taken it. Paper notes and pill organizers can help people keep track, but they do not provide a reminder when a dose is due.

With Dosely, users add a medication or supplement and set one or more daily dose times. The app shows their daily schedule, sends reminders when enabled, and lets them record whether they took each dose.

Dosely also doubles as a digital medicine cabinet. Users can list medications and supplements they have at home, including items they aren’t currently taking, and check the list on their phone before looking through their medicine cabinet.

## 2. Users and Roles

**User** — A person who manages their own items, schedules, dose reminders, recorded dose responses, and remaining supply on one Android device. Dosely supports one local user role.

## 3. Features

### 3.1 Manage tracked items

- **1.1** I can add an item, manually assign it to one category (Medication, Supplement, or Other), and add optional notes.
- **1.2** I can browse, search by name, and filter items in **My Items** and open an item to see its details, notes, schedule, reminder settings, and tracked supply.
- **1.3** I can edit an item's details and settings and add, edit, or clear its optional notes.
- **1.4** I can delete an item after confirming the action.

### 3.2 Set up schedules and reminders

- **2.1** I can save an item without a schedule or set one or more distinct dose times that repeat daily.
- **2.2** I can add, change, or remove dose times from an existing schedule.
- **2.3** I can enable or disable dose reminders for each scheduled item and receive a separate local notification for each dose when reminders are enabled.

### 3.3 Track scheduled doses

- **3.1** I can see today's scheduled doses and their statuses in chronological order in **Today**, review unanswered doses from yesterday, and preview the next few days.
- **3.2** I can respond to a scheduled dose in **Today** or from its notification using **Taken**, **Skip**, or **Remind later** when available, and undo a **Taken** or **Skip** response in the app within 15 minutes.

### 3.4 Track supply and refills

- **4.1** I can turn supply tracking on or off for each item and enter the number of remaining doses and a low stock threshold.
- **4.2** I can see and manually update remaining dose counts in **Refills** and see the same counts in the corresponding item details.
- **4.3** I can see the tracked supply decrease by one when I mark a scheduled dose as taken and the remaining count is above zero.
- **4.4** I can receive a local notification when an item newly qualifies as **Low stock**.

## 4. Acceptance Criteria

### 1. Manage tracked items

- **AC 1.1.1** — Saving an item with a name and one category adds it to **My Items**. The user can save it without notes or a schedule.
- **AC 1.1.2** — Notes are saved and displayed as free text and have no effect on dose scheduling or supply calculations.
- **AC 1.1.3** — The item name is required and cannot be empty or contain only whitespace. The same validation applies when adding or editing an item.
- **AC 1.1.4** — Multiple items may have the same name. Each item is stored and managed independently. When the user selects **Save item** in **Add Item**, the app checks whether an item with the same name already exists. The comparison ignores letter case and leading and trailing whitespace. If a match exists, the app shows the dialog "You already have an item named ‘{name}’. Add another one?" with **Cancel** and **Add anyway**. **Cancel** closes the dialog and keeps the form with its entered values. **Add anyway** saves a new, separate item. A name without a match is saved immediately, without the dialog.
- **AC 1.2.1** — The **All** filter shows every item, including items without a schedule and items with reminders off. Each category filter shows only items in that category.
- **AC 1.2.2** — Opening an item shows its name, category, notes, schedule, reminder setting, and remaining supply when tracking is enabled.
- **AC 1.2.3** — The user can search for items by name in **My Items**. Search is case-insensitive, supports partial matches, and updates the results as the user types.
- **AC 1.2.4** — Search works together with the selected category filter. Clearing the search restores all items matching the selected category. If no items match the search and category filter, display **No matching items**.
- **AC 1.2.5** — Each item row in **My Items** shows the item's name, category, next scheduled time or **No schedule**, and a notes indicator when notes are present. For scheduled items, a filled bell indicates that dose reminders are enabled and a crossed-out bell indicates that they are disabled. No bell is shown for an item without a schedule. Remaining doses are shown only when supply tracking is enabled. Selecting the row opens Item Details. 
- **AC 1.3.1** — The edit form shows saved values. The user can update the item, add or clear notes, and access schedule, reminder, and supply settings from the item details. Item Details offers one edit action for each section: **Basic information**, **Daily schedule** and **Supply tracking**. Each opens the edit form with only that section expanded; **Basic information** includes the notes, and the other sections can be expanded. For an item without a schedule, **Add schedule** replaces the edit action of **Daily schedule**. The supply edit action is always offered; the quick **Update count** action is offered only while supply tracking is enabled. Saving returns to Item Details. Saved changes remain visible after reopening the app.
- **AC 1.3.2** — In Add Item and Edit Item, the back arrow, the system Back action and **Cancel** behave the same. If the form differs from its state when it was opened, the app asks **Discard changes?** with **Keep editing** and **Discard**. Expanding or collapsing a section, or restoring an original value, is not a change. An unchanged form closes without asking. **Keep editing** keeps the form and its values. **Discard** closes the form without saving.
- **AC 1.4.1** — Cancelling deletion leaves the item in place. Confirming deletion removes it from **My Items**, **Today**, and **Refills** where applicable and cancels its pending reminders.

### 2. Set up schedules and reminders

- **AC 2.1.1** — Saving 06:00 and 22:00 produces two separate scheduled doses at those times each day. The same time cannot be saved twice for one item. Dose times are listed in chronological order, in the form also directly after a time is added.
- **AC 2.1.2** — An item saved without a schedule appears in **My Items** and, if supply tracking is enabled, in **Refills** under **No schedule**. It creates no new scheduled doses and does not appear in upcoming-day previews. It appears in **Today** only if previously scheduled doses are preserved under AC 2.2.1, with their applicable dose actions. The user can still update its tracked supply manually.
- **AC 2.1.3** — Creating a schedule does not create doses retroactively. For example, saving 08:00 and 20:00 at 14:00 creates only the 20:00 dose for the current day. Both doses appear on subsequent days.
- **AC 2.2.1** — Adding, changing, or removing a dose time updates the affected future doses and their reminders. Existing doses whose scheduled time has passed and doses already marked as **Taken** or **Missed** are preserved according to the existing Today, Yesterday, and Undo rules. Future pending doses associated with removed dose times are removed and their reminders are cancelled. Newly added dose times do not create doses retroactively. Schedule changes do not directly modify the remaining supply.
- **AC 2.2.2** — Removing the last dose time clears the schedule and cancels its pending reminders, including snoozed reminders. Previously scheduled doses preserved under AC 2.2.1 remain visible according to the existing display rules. The item remains in **My Items** and moves to **No schedule** in **Refills** if supply tracking is enabled.
- **AC 2.3.1** — With dose reminders enabled and the required Android permissions granted, the app schedules a separate local notification for each dose.
- **AC 2.3.2** — Disabling dose reminders cancels pending reminders for the item, including snoozed reminders. Its scheduled doses remain visible in **Today**.
- **AC 2.3.3** — When Android notifications are disabled for Dosely, notification delivery is blocked. The dose schedule, dose statuses, and availability of in-app dose actions follow the same rules as when notifications are enabled. If **Dose reminders** is enabled for an item, show **Notifications are turned off** below that setting and provide an **Open settings** action that opens Dosely’s Android notification settings. Keep the notice visible while notifications are disabled and the item’s reminder setting is enabled. Here and in AC 2.3.8 and 3.2.9, notifications are disabled or blocked when they are turned off for Dosely in Android’s app-level setting. The app does not detect a dose reminder notification channel that is turned off on its own: Android does not deliver the reminders, and the app shows no notice or suffix.
- **AC 2.3.4** — Dose reminders are enabled by default when a schedule is first created for an item. The user can disable them at any time. Editing an existing schedule preserves the saved reminder setting.
- **AC 2.3.5** — Daily dose times follow the device's current local time. When the device's time zone changes, future dose reminders are rescheduled to match the saved local dose times. The next time **Today** is shown after Dosely detects the change, it shows a brief message once: “Your time zone changed. Your dose schedule may have shifted.” The message disappears on its own and does not block the app.
- **AC 2.3.6** — After a device restart, the app automatically restores future dose reminders and unexpired snoozed reminders using locally stored data, subject to Android permissions and system restrictions. The user does not need to configure reminders again.
- **AC 2.3.7** — Dose reminders, including snoozed reminders, whose delivery time passed while the device was turned off are not delivered retroactively. Unanswered doses are displayed as **Overdue** according to the existing Today display rules.
- **AC 2.3.8** — For an item with a schedule, Item Details has a **Dose reminders** switch that shows **On** or **Off**. A change is saved at once, without a **Save** action, and has the same effect as the switch in the form: turning it off cancels pending and snoozed reminders (AC 2.3.2), and turning it on plans the eligible future reminders without restoring a cancelled snooze. Turning the switch on asks for the notification permission if it is not yet granted. While notifications are disabled, the notice of AC 2.3.3 appears below the switch. If the change cannot be saved, the switch keeps its previous state and the app shows **Your change wasn't saved. Try again.** An item without a schedule has no switch.

### 3. Track scheduled doses

- **AC 3.1.1** — **Today** opens on the current day and lists its doses by scheduled time. Each dose shows its item name, time, and status. Doses for items with reminders off are included.
- **AC 3.1.2** — In Today, the user can select any of the next five calendar days to view that day’s dose schedule. Each future day is a read-only preview with no dose actions. The screen title names the selected day and the date appears below it: **Today** with weekday and date, **Tomorrow** with weekday and date, and for later days the weekday name with the date. The bottom tab stays **Today**. At midnight a selected later date stays selected, and its title, doses and available actions are recomputed for the new current day under the existing rules: if it has become the current day, it is shown as **Today** with the current-day dose actions and the **Yesterday** section. If the current day is selected, the selection moves to the new current day.
- **AC 3.1.3** — A **Pending** dose whose scheduled time has passed is shown as **Overdue**. Its stored status remains **Pending**, and the applicable dose actions remain available.
- **AC 3.1.4** — At midnight, an unanswered dose remains **Pending**. On the following day, it appears as **Overdue** under **Yesterday**, with its original date and time. If the user selects **Taken** or **Skip** from that section, the dose remains visible there until the end of the day with its updated status (**Taken** or **Missed**). An unanswered dose disappears from **Today** at the end of that day without being marked **Missed** or changing the supply. The **Yesterday** section is visible only while it contains a dose.
- **AC 3.1.5** — A scheduled dose remains visible in **Today** when its tracked supply is zero and shows **Out of stock**. Its schedule and enabled reminders remain active.
- **AC 3.2.1** — Selecting **Taken** marks the selected dose as **Taken** and cancels its pending reminder. Selecting **Skip** marks it as **Missed** and cancels its pending reminder. The recorded status remains visible after reopening the app while the dose is shown in **Today**.
- **AC 3.2.2** — In **Today**, a **Pending** dose scheduled for the current day offers **Taken** and **Skip**, including before its scheduled time. **Remind later** becomes available at the scheduled time if the item still has a schedule and its dose reminders are enabled. Selecting **Remind later** schedules a reminder 15 minutes after the action and leaves the dose **Pending**. Repeating the action replaces the previous snoozed reminder for that dose.
- **AC 3.2.3** — When an item's reminders are disabled or its schedule has been removed, a pending dose in **Today** offers **Taken** and **Skip**. A previous-day dose also offers only **Taken** and **Skip**, including from any snoozed notification delivered after midnight.
- **AC 3.2.4** — A reminder snoozed at 23:50 is due at 00:05 and still refers to the original dose. Actions on that dose leave the next day's doses and reminders unchanged.
- **AC 3.2.5** — Dismissing a dose notification without choosing an action leaves the selected dose **Pending** and its supply unchanged.
- **AC 3.2.6** — An action on one dose affects only that dose. For example, selecting **Skip** for the 06:00 dose leaves the 22:00 dose's time, status, and reminder unchanged.
- **AC 3.2.7** — **Today** offers **Undo** for 15 minutes after the user records **Taken** or **Skip**, whether the response was recorded in the app or from a notification. The window starts when the response is recorded and continues across midnight and app restarts. A time zone change that moves the dose to a future day ends its **Undo** availability (AC 3.2.8). When the window expires, **Undo** disappears and the dose follows the display rules in AC 3.1.4. If a dose would disappear at midnight while **Undo** is still available, it remains visible in **Today** until the window expires or the user selects **Undo**.
- **AC 3.2.8** — Selecting **Undo** within the window returns the dose to **Pending**. If its scheduled time has passed, it appears as **Overdue**. **Undo** leaves any cancelled reminder cancelled. The user can select **Remind later** again if available. Once the window expires, the recorded response is final. If the dose no longer meets the display rules in AC 3.1.4 after **Undo**, it is removed from **Today** immediately.
  - **Yesterday exception:** If the user selects **Undo** after midnight for a previous-day dose answered before midnight, the dose returns to **Pending** and appears under **Yesterday** as **Overdue** with its original date and time. The user can then mark it again with **Taken** or **Skip**. Its original reminder stays cancelled, also after the item's dose reminders are turned off and on again. A dose from an earlier day than yesterday is removed from **Today** after **Undo**.
  - **Time zone change:** If a time zone change moves the date of an answered dose to a future day, the dose leaves the main **Today** view. It appears only in the preview of that day, with its recorded status and no actions. While the dose belongs to a future day, **Undo** is unavailable, even if time remains in its original 15-minute window. The time zone change itself does not change the recorded response or restore a cancelled reminder. **Today** shows no extra section or notice for this dose and does not show its date in the previous zone.
- **AC 3.2.9** — After **Remind later** in **Today**, the app shows **Reminder snoozed until {time}**. The dose card keeps its original time and adds **Reminder at {time}**, in the device's 12-hour or 24-hour format; the line also appears for a snooze made from a notification, and the same rules for showing, updating and removing it apply wherever the snooze was made. A new snooze updates the time. While Dosely's notifications are blocked (AC 2.3.3), the message also says that notifications are turned off and the card line ends with **· Notifications off**; this suffix follows the current permission state, also after returning from system settings. The line remains after leaving the screen and restarting the app. It disappears when the dose is answered (**Undo** does not restore it), when the item's reminders are turned off or its schedule is removed, and once the reminder time has passed.

### 4. Track supply and refills

- **AC 4.1.1** — The user can enable tracking and enter the remaining count and threshold as nonnegative whole numbers. Negative and fractional values are rejected.
- **AC 4.1.2** — Turning supply tracking off removes the item from **Refills** and leaves it in **My Items**.
- **AC 4.1.3** — Supply tracking is disabled by default when a new item is created. The user can save an item without entering a remaining dose count or a low stock threshold. Supply tracking can be enabled independently of the item's schedule and dose reminder settings.
- **AC 4.1.4** — Disabling supply tracking preserves the last saved remaining dose count and low stock threshold. When tracking is enabled again, these values are prefilled and can be reviewed or edited before saving.
- **AC 4.2.1** — **Refills** shows tracked items in the following group order:
  1. **Low stock** — Items with a schedule and a count at or below their threshold. Items at zero show **Out of stock** within this group.
  2. **In use** — Items with a schedule and a count above their threshold.
  3. **No schedule** — Items without a schedule. Their counts are visible and editable, and the rows show neither **Low stock** nor **Out of stock**.
- **AC 4.2.2** — Each group is sorted from fewest to most remaining doses, placing items at zero first within **Low stock**.
- **AC 4.2.3** — Manually updating a count in **Refills** or in the item details shows the same saved value in both places, including after reopening the app. Existing dose statuses stay unchanged.
- **AC 4.2.4** — In **Refills**, items in the **Low stock** group have their remaining dose count visually highlighted. Items at zero display an **Out of stock** label. Stock status is communicated through both color and text, not color alone.
- **AC 4.3.1** — An accepted **Taken** response deducts one from the tracked count only when supply tracking is enabled and the count is above zero. Duplicate actions for the same recorded response do not deduct again. At zero, **Taken** still records the response and the count stays at zero.
- **AC 4.3.2** — **Skip**, **Remind later**, and notification dismissal leave the count unchanged.
- **AC 4.3.3** — **Undo** restores one dose only if the response being undone deducted one and the user has not manually updated that item's count since the response. Undoing **Skip** or a **Taken** response that did not deduct a dose leaves the count unchanged. If a manual update occurred, **Undo** restores only the dose status and preserves the current count. Disabling or re-enabling supply tracking does not change these rules. If supply tracking is disabled, any applicable stock restoration updates the preserved count without enabling tracking.
- **AC 4.4.1** — When Android notifications are permitted, Dosely sends one notification when an item goes from not qualifying to qualifying as **Low stock**. It qualifies when supply tracking is enabled, a schedule exists, and the count is at or below its threshold. Dose reminder settings do not affect this rule.
- **AC 4.4.2** — At a threshold of 3, a count change from 5 to 3 triggers a notification. Adding a schedule to a tracked item at 2 with a threshold of 3 also triggers one. Raising the threshold from 3 to 5 for a scheduled item at 4 triggers one as well.
- **AC 4.4.3** — While an item continues to qualify as **Low stock**, it receives no additional stock notifications, including when the count reaches zero. At a threshold of zero, the first drop to zero does trigger a notification. After the item stops qualifying, a later transition into **Low stock** can trigger a new notification.

## 5. Constraints

- Dosely is an Android app built with Kotlin and Jetpack Compose.
- Items, categories, notes, schedules, reminder settings, dose statuses, and supply data are stored on the device using Room (SQLite).
- Core features work offline. Local notifications depend on Android permissions and device settings.
- Dose times repeat daily. **Remind later** uses a fixed 15-minute delay. **Undo** has a separate 15-minute window.
- The MVP uses English for screens, action labels, and notifications. Item names and notes can be entered in any language.

### Accessibility (Today, Item Details, Add Item and Edit Item)

- **ACC-1** — At 200% font size nothing is cut off or overlaps and every action stays reachable, if necessary by scrolling. The layout may rearrange.
- **ACC-2** — Icon-only controls have a description that names their action. Decorative icons need none.
- **ACC-3** — With TalkBack the user can record a dose, edit an item, switch dose reminders and delete an item. The reminders switch announces its name and current state.
- Touch targets are at least 48 dp, and dose and stock states are expressed in text, not by colour alone.

### Privacy

- App data is excluded from cloud backup and device transfer.
- Notifications contain the item name. Whether it is visible on the lock screen follows the phone's notification settings; Dosely does not override them.

## 6. Out of Scope

- **User registration, login, cloud storage, and synchronization.**
- **iOS support and integrations with pharmacies or healthcare providers.**
- **Medication and supplement advice**, including recommendations on what to take, how much to take, when to take it, and whether items can be taken together.
- **Barcode scanning and automatic product identification.**
- **Optional package photos and automatic text extraction** from packaging or leaflets.
- **A dedicated dose history screen, statistics, and reports.**
- **Flexible dose schedules**, such as selected weekdays, alternate days, or repeating cycles.
- **Custom dose sizes**, such as defining a dose as half a tablet or 5 mL.
- **Individual package tracking.** The MVP stores one total count of remaining doses per item.
- **Automatic conversion of package quantities to doses.** Users enter the remaining dose count manually.
- **Estimated refill dates.**
- **Interface language switching.** The MVP uses English for screens, action labels, and notifications.
- **Dark theme, accessibility work beyond ACC-1 to ACC-3 and a formal conformance assessment.**
- **Automatically marking doses as missed.** A pending dose is displayed as **Overdue** after its scheduled time. Only selecting **Skip** marks it as **Missed**.
- **Automatic repeat reminders for the same dose.** An unanswered or dismissed reminder is repeated only when the user selects **Remind later**. Each scheduled dose has its own reminder when dose reminders are enabled.

## 7. Decided Questions

| Question | Decision |
|---|---|
| Is a schedule required? | An item can be saved without a schedule for its notes or tracked supply. Scheduled doses appear in Today even with dose reminders off. |
| What does Overdue mean? | Overdue is a display label for a Pending dose whose scheduled time has passed. Selecting Skip records Missed. |
| When can a dose be snoozed? | **Remind later** is available at or after the scheduled time for a **Pending** dose scheduled for the current day, while the item has a schedule and its dose reminders are enabled. Repeated snoozes replace the previous snoozed reminder for that dose. |
| What happens at midnight? | Unanswered doses appear in Today through the following day. A snooze set before midnight can fire after midnight and still refers to the original dose. Previous-day doses offer Taken and Skip. |
| Can the user correct a dose response? | Undo is available in Today for 15 minutes after Taken or Skip, including responses made from a notification. It returns the dose to Pending and reverses any actual deduction unless the count was manually updated in the meantime, even if supply tracking was disabled or re-enabled. If the dose is past its normal display period, it disappears from Today after Undo. A previous-day dose answered before midnight and undone after midnight returns under Yesterday as Overdue and can be marked again. |
| Does Undo restore a cancelled reminder? | The cancelled reminder stays cancelled. It also stays cancelled after the item's dose reminders are turned off and on again. The user can select Remind later again when available. |
| What happens to Undo after a time zone change? | If the dose's date moves to a future day, the dose leaves the main Today view and appears only in that day's read-only preview with its recorded status. Undo is unavailable while the dose belongs to a future day, even within the original 15 minutes. The recorded response and any cancelled reminder stay unchanged. |
| Does the app tell the user about a time zone change? | Yes. The next time Today is shown after Dosely detects the change, a brief non-blocking message says “Your time zone changed. Your dose schedule may have shifted.” It appears once and disappears on its own. |
| How is supply measured? | The user manually enters a count of remaining doses per item. Taken deducts one when possible, with a minimum count of zero. |
| When does a low stock notification fire? | It fires when a tracked item with a schedule first qualifies as Low stock. A lower count, a new schedule, or a threshold change can trigger that transition. |
| What happens at zero stock? | A scheduled item shows Out of stock and keeps its schedule and enabled reminders. Taken can still be recorded at zero. Reaching zero sends a stock notification only if it is a new transition into Low stock. |
| What happens when a new item has the same name as an existing one? | **Add Item** asks for confirmation before saving. The name check ignores letter case and leading and trailing whitespace. **Add anyway** creates a separate item, and **Cancel** returns to the filled form. Editing an existing item does not show the dialog. |
| Can an item be saved without supply data? | Yes. Supply tracking is off by default and independent of dose reminders. Disabling it preserves the last saved values for review when re-enabled. |
| Are doses created retroactively when a schedule is first saved? | No. Only doses whose scheduled time has not passed are created. |
| What happens when a schedule is edited or removed? | Already elapsed doses and recorded Taken or Missed doses are preserved under the Today, Yesterday, and Undo rules. Removed future pending doses and their reminders are cancelled. New doses are not created retroactively. |
| What happens after a device restart? | Future dose reminders and unexpired snoozed reminders are restored automatically. Missed reminder deliveries are not replayed. |
| Which interface languages does the MVP support? | English for the interface and notifications. Switching between English and Slovak is a possible future feature. |
| Does the app detect a turned-off dose reminder notification channel? | No. This is an accepted limitation of the MVP: the notice and the suffix follow only the app-level notification setting (AC 2.3.3). |


## 8. Open Questions

None at this time.
