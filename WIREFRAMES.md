# Dosely Wireframes

Android MVP · Ocean Blue · Light mode · English UI

Use these screen layouts alongside [DESIGN.md](DESIGN.md). [SPEC.md](SPEC.md) defines behavior and acceptance criteria. The tables show screen elements from top to bottom.

## Navigation flows

| Entry | Steps | Destination |
|---|---|---|
| Launch | Open the app | **Today** with the current date selected |
| Today date strip | Select one of the next five dates, then select **Today** | Read-only preview, then the current-day timeline |
| My Items | **Add item** → complete the form → **Save item** | **My Items** with the new item |
| Item Details | **Edit item**, **Add schedule**, **Edit schedule** or **Edit supply** → **Save changes** | **Item Details** with the saved values |
| Item Details | **Delete item** → confirm **Delete** | The list the user opened the item from |
| Refills | Tap an item row | **Item Details**. Back returns to **Refills**. |
| Refills | Tap the pencil → edit the count → **Save** | **Refills** with the updated count and group |

**Cancel** closes the form or dialog without applying the draft. Back from **Item Details** returns to the list the user opened it from.

## Today

| Area | Layout |
|---|---|
| Header | Today and the selected date |
| Mini calendar | **Today** followed by the next five calendar days. Today is selected on entry. |
| Dose cards | Chronological cards showing scheduled time, item name and state. Use **Pending**, **Overdue**, **Taken**, or **Missed**. Show **Out of stock** when applicable. |
| Card actions | **Taken**, **Skip**, and **Remind later** when available. A recorded response can show **Undo** during its 15-minute window. |
| Yesterday | Separate section when there are eligible prior-day doses. Show original date and time with applicable actions. |
| Time zone notice | After a time zone change, a brief snackbar above the bottom navigation: “Your time zone changed. Your dose schedule may have shifted.” Shown once, the next time Today is shown. It has no action, disappears on its own and does not block the screen. |
| Bottom navigation | **Today** · My Items · Refills |

Future date selection shows a read-only preview. For the empty Today screen, show **No scheduled doses**, “Add an item with a daily schedule to see your upcoming doses here.”, and **Go to My Items** below the mini calendar. The mini calendar is always shown, also on the first launch with no data, and selecting another day works there; a selected day without doses shows “No doses scheduled for this day.” instead of the empty state.

### Today variants

| Variant | What the user sees | Available actions |
|---|---|---|
| Current-day pending dose before its time | Scheduled time, item name and **Pending** | **Taken**, **Skip** |
| Current-day unanswered dose at or after its time | Original time and item name. The status shows **Overdue** once the time has passed. | **Taken**, **Skip**, and **Remind later** if the item still has a schedule and dose reminders are enabled |
| Recorded response | Original time and **Taken** or **Missed** | **Undo** during the 15-minute window |
| Yesterday | A separate section with the original date and time. Unanswered doses show **Overdue**. Answered doses follow the visibility rules in [SPEC.md](SPEC.md). | **Taken** and **Skip** for pending doses. **Undo** while available. |
| Future date | Selected date and a chronological preview of scheduled doses. A dose answered before a time zone change moved it to this day shows its recorded status. | Date navigation |

Show **Out of stock** alongside the dose status where applicable. Keep the original time on the card after **Remind later**.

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
| Basic information | Category and Notes |
| Daily schedule | Saved dose times or **No schedule**, plus the dose reminder setting when applicable. While Android blocks Dosely's notifications and **Dose reminders** is on, **Notifications are turned off** and **Open settings** appear below the setting (AC 2.3.3). |
| Supply tracking | Remaining doses, low stock threshold, and applicable stock status |
| Edit actions | **Edit item**, **Add schedule** or **Edit schedule**, and **Edit supply** as applicable |
| Delete action | **Delete item**, followed by a confirmation dialog with **Cancel** and **Delete** |

## Add Item / Edit Item

| Area | Layout |
|---|---|
| Header | Back navigation and **Add Item** or **Edit Item** |
| Basic information | Expandable section with **Name**, **Category**, and optional **Notes** |
| Daily schedule | Expandable section with daily dose times, **Add time**, a remove action per time, and **Dose reminders**. While Android blocks Dosely's notifications and the **Dose reminders** switch is on, **Notifications are turned off** and **Open settings** appear below it, as on Item Details (AC 2.3.3). Use the Android time picker for time selection. |
| Supply tracking | Expandable section with the tracking toggle, **Remaining doses**, and **Low stock threshold** |
| Form actions | **Cancel** and **Save item** in Add mode, or **Cancel** and **Save changes** in Edit mode |

Both modes use the same form. On Add, the optional Daily schedule and Supply tracking sections start collapsed, with no schedule and tracking off. On Edit, prefill saved values.

### Add and Edit form states

| Section | Add Item on entry | Edit Item on entry |
|---|---|---|
| Basic information | Expanded with empty Name, category choices and optional Notes. | Prefill the saved name, category and notes. |
| Daily schedule | Collapsed. The draft starts without dose times. | Prefill the saved times and reminder setting. Open this section when entered through **Add schedule** or **Edit schedule**. |
| Supply tracking | Collapsed. Tracking starts off. | Prefill the tracking toggle and saved values. Reveal the preserved count and threshold when the user turns tracking back on. Open this section when entered through **Edit supply**. |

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
