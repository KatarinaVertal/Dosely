# Dosely Wireframes

Android MVP · Ocean Blue · Light mode · English UI

Use these screen layouts alongside [DESIGN.md](DESIGN.md). [SPEC.md](SPEC.md) defines behavior and acceptance criteria. The tables show screen elements from top to bottom. Exact wording is in [User-facing texts](#user-facing-texts).

The layouts include changes approved on 2026-12-13 that are not implemented yet: section edit actions and the reminders switch in Item Details, the day title and card layout in Today, the snooze confirmation, the discard dialog and the order of dose times ([SPEC.md](SPEC.md) lists the criteria). The images are design mockups, not screenshots of the app and not a verification result; their items and times are examples. Touch target sizes, large text and TalkBack have to be checked in the running app.

## Navigation flows

| Entry | Steps | Destination |
|---|---|---|
| Launch | Open the app | **Today** with the current date selected |
| Today date strip | Select one of the next five dates, then select **Today** | Read-only preview, then the current-day timeline |
| My Items | **Add item** → complete the form → **Save item** | **My Items** with the new item |
| Item Details | A section's edit action (pencil) or **Add schedule** → **Save changes** | **Item Details** with the saved values |
| Add Item / Edit Item with changes | Back arrow, system Back or **Cancel** → **Discard changes?** | **Discard** leaves the form; **Keep editing** stays on it |
| Item Details | **Delete item** → confirm **Delete** | The list the user opened the item from |
| Refills | Tap an item row | **Item Details**. Back returns to **Refills**. |
| Refills | Tap the pencil → edit the count → **Save** | **Refills** with the updated count and group |

**Cancel** never applies the draft: on a dialog it closes the dialog, and on a changed form it first asks **Discard changes?** (AC 1.3.2). Back from **Item Details** returns to the list the user opened it from.

## Today

| Area | Layout |
|---|---|
| Header | **Today**, **Tomorrow** or the weekday of the selected day, with the date below |
| Mini calendar | **Today** followed by the next five calendar days. Today is selected on entry. |
| Dose cards | Chronological cards showing scheduled time, item name and state. Use **Pending**, **Overdue**, **Taken**, or **Missed** as a label at the top right. An **Overdue** card has a red border. Show **Out of stock** when applicable. A snoozed dose adds **Reminder at {time}** above its actions. |
| Card actions | **Taken** (filled), **Skip** (outlined), and **Remind later** (text button) when available. A recorded response can show **Undo** (outlined) during its 15-minute window. Buttons wrap when space is short. |
| Snooze confirmation | A brief snackbar above the bottom navigation after **Remind later** |
| Yesterday | Separate section when there are eligible prior-day doses. Show original date and time with applicable actions. |
| Time zone notice | After a time zone change, a brief snackbar above the bottom navigation: “Your time zone changed. Your dose schedule may have shifted.” Shown once, the next time Today is shown. It has no action, disappears on its own and does not block the screen. |
| Bottom navigation | **Today** · My Items · Refills |

Future date selection shows a read-only preview. For the empty Today screen, show **No scheduled doses**, “Add an item with a daily schedule to see your upcoming doses here.”, and **Go to My Items** below the mini calendar. The mini calendar is always shown, also on the first launch with no data, and selecting another day works there; another selected day without doses shows “No doses scheduled for this day.”, and the current day without doses, while other doses exist, shows “No doses scheduled for today.”

### Today variants

| Variant | What the user sees | Available actions |
|---|---|---|
| Current-day pending dose before its time | Scheduled time, item name and **Pending** | **Taken**, **Skip** |
| Current-day unanswered dose at or after its time | Original time and item name. The status shows **Overdue** once the time has passed. | **Taken**, **Skip**, and **Remind later** if the item still has a schedule and dose reminders are enabled |
| Recorded response | Original time, item name and a neutral **Taken** or **Missed** label. No red border and no reminder line. | **Undo** (outlined) during the 15-minute window; afterwards no action |
| Yesterday | A separate section with the original date and time. Unanswered doses show **Overdue**. Answered doses follow the visibility rules in [SPEC.md](SPEC.md). | **Taken** and **Skip** for pending doses. **Undo** while available. |
| Snoozed dose | Original time, status and **Reminder at {time}**, with **· Notifications off** while Dosely's notifications are blocked (AC 2.3.3) | As for an unanswered dose |
| Future date | **Tomorrow** or the weekday as title, the date and a chronological preview of scheduled doses. A dose answered before a time zone change moved it to this day shows its recorded status. | Date navigation |

Show **Out of stock** alongside the dose status where applicable. Keep the original time on the card after **Remind later**.

**Yesterday** follows the cards of the current day, under its own heading, and only on **Today**. Its cards look like current-day cards, with the original date above the time (for example **Sat, 12 Dec**). An unanswered dose has the **Overdue** label and red border and offers **Taken** and **Skip**, never **Remind later**. An answered dose looks like a recorded response. A dose snoozed before midnight keeps its **Reminder at {time}** line here until that time passes.

With notifications blocked, Today changes only after a snooze: the snackbar adds that notifications are turned off, and the reminder line of that card ends with **· Notifications off**. Cards without a snooze look as usual. On Item Details the notice sits directly below the reminders switch.

### Today mockups

| Current day with a snoozed dose | Next day preview |
|---|---|
| <img src="wireframes/today.png" alt="Today mockup: an overdue dose with a reminder line, an overdue dose and a pending dose" width="320"> | <img src="wireframes/tomorrow.png" alt="Tomorrow mockup: three pending doses without actions" width="320"> |

| After **Taken** and **Skip**, during the **Undo** window |
|---|
| <img src="wireframes/today-answered.png" alt="Two dose cards labelled Taken and Missed, each with an outlined Undo button" width="320"> |

## My Items

| Area | Layout |
|---|---|
| Header | **My Items** and “Your personal medicine cabinet” |
| Search | **Search items** |
| Category filters | **All** · Medication · Supplement · Other |
| Item cards | Name and category, next dose time or **No schedule**, a notes indicator when notes are present, a reminder status icon when the item has a schedule, and remaining doses when supply tracking is enabled. Show a filled bell when dose reminders are on and a crossed-out bell when they are off. Hide the reminder icon when the item has no schedule. Tapping the card opens Item Details. |
| Add action | **+ Add item** below the list |
| Bottom navigation | Today · **My Items** · Refills |

For an empty cabinet, show **Your cabinet is empty**, “Add your medications, supplements or other items to get started.”, and **Add your first item**. For a search or filter with no results, show **No matching items**.

## Item Details

| Area | Layout |
|---|---|
| Header | Back navigation and the item name |
| Basic information | Card with a pencil, Category and Notes |
| Daily schedule | Card with a pencil, the dose times in order and the **Dose reminders** switch with **On** or **Off**. While Android blocks Dosely's notifications and the switch is on, **Notifications are turned off** and **Open settings** appear below it (AC 2.3.3). Without a schedule: **No schedule** and **Add schedule**, with no pencil and no switch. |
| Supply tracking | Card with a pencil, remaining doses, low stock threshold, applicable stock status and **Update count**. With tracking off: **Supply tracking is off** and the pencil, without **Update count**. |
| Delete action | **Delete item**, separated at the bottom of the screen, followed by a confirmation dialog with **Cancel** and **Delete** |

### Item Details mockups

| With schedule and supply | Without schedule, tracking off |
|---|---|
| <img src="wireframes/item-details.png" alt="Item Details mockup with a pencil on each section, a reminders switch, Update count and Delete item" width="320"> | <img src="wireframes/item-details-empty.png" alt="Item Details mockup with Add schedule and supply tracking off" width="320"> |

## Add Item / Edit Item

| Area | Layout |
|---|---|
| Header | Back navigation and **Add Item** or **Edit Item** |
| Basic information | Expandable section with **Name**, **Category**, and optional **Notes** |
| Daily schedule | Expandable section with daily dose times in chronological order, **Add time**, a remove action per time, and **Dose reminders**. While Android blocks Dosely's notifications and the **Dose reminders** switch is on, **Notifications are turned off** and **Open settings** appear below it, as on Item Details (AC 2.3.3). Use the Android time picker for time selection. |
| Supply tracking | Expandable section with the tracking toggle, **Remaining doses**, and **Low stock threshold** |
| Form actions | **Cancel** and **Save item** in Add mode, or **Cancel** and **Save changes** in Edit mode |

Both modes use the same form. On Add, the optional Daily schedule and Supply tracking sections start collapsed, with no schedule and tracking off. On Edit, prefill saved values.

### Add and Edit form states

| Section | Add Item on entry | Edit Item on entry |
|---|---|---|
| Basic information | Expanded with empty Name, category choices and optional Notes. | Prefill the saved name, category and notes. Expanded only when entered through its pencil. |
| Daily schedule | Collapsed. The draft starts without dose times. | Prefill the saved times and reminder setting. Expanded only when entered through its pencil or **Add schedule**. |
| Supply tracking | Collapsed. Tracking starts off. | Prefill the tracking toggle and saved values. Reveal the preserved count and threshold when the user turns tracking back on. Expanded only when entered through its pencil. |

On Edit, the sections that are not expanded on entry can be opened by the user; their values are kept.

### Discard changes dialog

Shown when a changed form is left through the back arrow, system Back or **Cancel** (AC 1.3.2). Expanding sections or restoring a value is not a change.

| Area | Layout |
|---|---|
| Message | Discard changes? |
| Actions | **Keep editing** and **Discard** |

### Duplicate name dialog (Add Item)

Shown after **Save item** when the form is otherwise valid and an existing item has the same name. The comparison ignores letter case and leading and trailing whitespace. Edit Item never shows this dialog.

| Area | Layout |
|---|---|
| Message | You already have an item named ‘{name}’. Add another one? (`{name}` is the entered name without leading and trailing whitespace.) |
| Actions | **Cancel** and **Add anyway** |

**Cancel** closes the dialog and keeps the Add Item form with all entered values. **Add anyway** saves a new, separate item and returns to **My Items**. A name with no match saves immediately without the dialog.

## Refills

| Area | Layout |
|---|---|
| Header | **Refills** |
| Low stock | Scheduled items at or below their threshold. Highlight remaining doses and use the **Out of stock** label at zero. |
| In use | Scheduled items above their threshold |
| No schedule | Items with tracked supply and no schedule |
| Item rows | Item name, remaining doses, and a pencil action. Tap the item to open Item Details. Tap the pencil to open the quick count editor. |
| Bottom navigation | Today · My Items · **Refills** |

Sort each group from fewest to most remaining doses. The count editor supports direct entry and **−** / **+** controls with **Save**. Saving updates the item’s group when applicable. The screen omits search and category filters.

For an empty Refills screen, show **No supplies tracked**, “Enable supply tracking for an item to keep track of your remaining doses.”, and **Go to My Items**.

## User-facing texts

The exact English texts of the app. [SPEC.md](SPEC.md) defines when they appear. `{…}` stands for a value. Dose times use the device's 12-hour or 24-hour format. Item names and notes are shown as entered. “—” means no acceptance criterion requires the exact wording. **New** marks texts of changes that are not implemented yet; the other texts are taken from the current code.

### Common

| Situation | Text | AC |
|---|---|---|
| Bottom tabs | Today · My Items · Refills | — |
| Back arrow description | Back | ACC-2 |
| Saving a change failed | Your change wasn't saved. Try again. | 2.3.8 |
| Reminder and schedule update failed | Couldn't update your dose schedule. Your saved items are unchanged. · **Retry** | — |

### Today

| Situation | Text | AC |
|---|---|---|
| Title, current day | Today, with `{weekday}, {day} {month}` below (**New** title rule) | 3.1.2 |
| Title, next day (**New**) | Tomorrow, with `{weekday}, {day} {month}` below | 3.1.2 |
| Title, later day (**New**) | `{weekday}`, with `{day} {month}` below | 3.1.2 |
| Date strip | Today · `{short weekday} {day}` | 3.1.2 |
| Dose status | Pending · Overdue · Taken · Missed | 3.1.1, 3.1.3, 3.2.1 |
| Stock at zero | Out of stock | 3.1.5 |
| Dose actions | Taken · Skip · Remind later · Undo | 3.2.2, 3.2.7 |
| Previous-day section and card date | Yesterday · `{short weekday}, {day} {short month}` | 3.1.4 |
| Snooze confirmed (**New**) | Reminder snoozed until {time} | 3.2.9 |
| Snooze confirmed, notifications blocked (**New**) | Reminder snoozed until {time}. Notifications are turned off. | 3.2.9 |
| Card line of a snoozed dose (**New**) | Reminder at {time} | 3.2.9 |
| Card line, notifications blocked (**New**) | Reminder at {time} · Notifications off | 3.2.9 |
| After a time zone change | Your time zone changed. Your dose schedule may have shifted. | 2.3.5 |
| No item has a dose | No scheduled doses · Add an item with a daily schedule to see your upcoming doses here. · **Go to My Items** | — |
| Current day without doses | No doses scheduled for today. | — |
| Preview day without doses | No doses scheduled for this day. | — |

### My Items

| Situation | Text | AC |
|---|---|---|
| Header | My Items · Your personal medicine cabinet | — |
| Search field and its clear icon | Search items · Clear search | 1.2.3, ACC-2 |
| Category filters | All · Medication · Supplement · Other | 1.2.1 |
| Add action | Add item | — |
| Next dose | Next dose today at {time} · Next dose tomorrow at {time} · Next dose at {time} · No schedule | 1.2.5 |
| Row icon descriptions | Has notes · Dose reminders on · Dose reminders off | 1.2.5, ACC-2 |
| Tracked supply | 1 dose left · {count} doses left | 1.2.5 |
| Empty cabinet | Your cabinet is empty · Add your medications, supplements or other items to get started. · **Add your first item** | — |
| No search or filter result | No matching items | 1.2.4 |

### Item Details

| Situation | Text | AC |
|---|---|---|
| Section headings | Basic information · Daily schedule · Supply tracking | 1.2.2 |
| Labels | Category · Notes · No notes · Remaining doses · Low stock threshold | 1.2.2 |
| Edit action descriptions (**New**) | Edit basic information · Edit daily schedule · Edit supply tracking | 1.3.1, ACC-2 |
| Item without a schedule | No schedule · **Add schedule** | 1.3.1 |
| Reminder switch (**New** switch) | Dose reminders · On · Off | 2.3.8 |
| Notifications blocked | Notifications are turned off · **Open settings** | 2.3.3 |
| Stock status | Low stock · Out of stock | 4.2.4 |
| Tracking off | Supply tracking is off | 4.1.2 |
| Quick count action | Update count | 4.2.3 |
| Delete action | Delete item | 1.4.1 |
| Delete confirmation | Delete item? · {name} and its schedule, dose records and supply will be removed. · **Cancel** · **Delete** | 1.4.1 |

### Add Item and Edit Item

| Situation | Text | AC |
|---|---|---|
| Title | Add Item · Edit Item | — |
| Fields | Name · Category · Notes (optional) · Dose reminders · Track supply · Remaining doses · Low stock threshold | 1.1.1, 4.1.1 |
| Section state for TalkBack | Expand · Collapse · Expanded · Collapsed | ACC-3 |
| No dose time in the draft | No dose times yet. The item is saved without a schedule. | 2.1.2 |
| Time rows | Add time · Remove {time} | 2.2.1, ACC-2 |
| Time picker | Select time · OK · Cancel · Switch to clock input · Switch to text input | ACC-2 |
| Form actions | Cancel · Save item · Save changes | 1.3.2 |
| Field errors | Enter a name · Choose a category · This time is already in the schedule · Choose a valid time · Enter a number · Enter a whole number · Enter 0 or more · Enter a number up to {max} | 1.1.3, 2.1.1, 4.1.1 |
| Duplicate name | You already have an item named ‘{name}’. Add another one? · **Cancel** · **Add anyway** | 1.1.4 |
| Unsaved changes (**New**) | Discard changes? · **Keep editing** · **Discard** | 1.3.2 |

### Refills and count editor

| Situation | Text | AC |
|---|---|---|
| Group headings | Low stock · In use · No schedule | 4.2.1 |
| Count at zero | Out of stock | 4.2.4 |
| Row edit icon description | Edit count for {name} | ACC-2 |
| Count editor | Update remaining doses · Remaining doses · Decrease · Increase · Save · Cancel | 4.2.3 |
| Nothing tracked | No supplies tracked · Enable supply tracking for an item to keep track of your remaining doses. · **Go to My Items** | — |

### Android notifications

| Situation | Text | AC |
|---|---|---|
| Dose reminder | Title {name}; Dose scheduled for {time}; actions Taken · Skip · Remind later | 2.3.1, 3.2.3 |
| Reminder for a previous day | Dose scheduled for {short weekday}, {day} {short month} at {time} | 3.2.4 |
| Dose reminder group | Dose reminders | — |
| Low stock | Title Low stock; {name} is out of stock · {name}: 1 dose left · {name}: {count} doses left | 4.4.1 |
| Channel: dose reminders | Dose reminders — A reminder when a scheduled dose is due | — |
| Channel: low stock | Low stock — A notice when a tracked item newly runs low | — |
