# Guest user guide

[العربية](USER_GUIDE.ar.md)

## Getting started

Open the address your hotel gave you and sign in. The button with the language name switches
between English and Arabic. Your account menu (the person icon at the top) has **Change password**
and **Sign out**. On a wide screen the main menu is a sidebar, with your name and role at the bottom.
On a narrow screen, such as a tablet held upright, it is behind the ☰ button.

After five wrong passwords, the username is locked for 15 minutes.

| Role | Can do |
|---|---|
| **Manager** (Admin) | Everything, including rooms, users, settings, refunds, reports and approving online bookings (receptionists can approve too) |
| **Receptionist** | Guests, reservations, check-in and check-out, payments, bill additions, marking rooms clean |
| **Employee** | Only **Additions**: adding restaurant, laundry, spa and similar items to a staying guest's bill |
| **Viewer** | See rooms, availability and today's counts. No guest details or money |
| **Guest** | Books their own stay online and sees only their own bookings (see [Booking online](#booking-online-guests)) |

Staff accounts are created by the manager under **Settings → Users**. Guests create their own with
**New guest? Create an account** on the sign-in page; a manager cannot create or change them.

## The day

**Dashboard** greets you by the hotel's time and shows, from top to bottom:

- **Occupancy now:** how many rooms have a guest checked in, out of all rooms.
- **Six figures:** today's arrivals and departures, and the occupied, available, under-maintenance
  and needing-cleaning rooms. **Available rooms** can be booked for tonight. **Clean and ready now**
  is how many of them are clean.
- **Needs attention** (only when there is something): guests who have not arrived, guests past their
  check-out date, and online payments to check.
- **The key rack:** one key for each active room.
- **On the desk:** the booking lists, such as arrivals, departures, **Next arrivals** and
  **Recently booked**. Guests who are late arriving or leaving get their own lists, outlined in red.
  Select a booking to open it. The numbers of active and upcoming reservations are beside the
  heading. Viewers do not see these lists.
- **The folio** (admins): the money figures, with date choices. They are explained under
  [Reports](#reports-admins).

| Key | Meaning |
|---|---|
| **Occupied** | A guest is in the room |
| **Fixing** | The room is under maintenance |
| **Clean me** | The room needs cleaning |
| **Reserved** | Booked for tonight; the guest has not checked in |
| **Ready** | Clean, with no booking tonight |

A key shows one word. If more than one applies, the one higher in this table wins: for example, a
room booked for tonight that still needs cleaning shows **Clean me**. Admins and receptionists can
press the key of a room with a booking to open it.

## Rooms

A room has a **condition** (Clean, Dirty, Maintenance). Whether someone is in it comes from the
reservations, so a room can be occupied and under maintenance, or vacant and dirty.

- **After housekeeping:** in **Rooms → Room list**, press **Mark clean**.
- **Availability:** **Rooms → Availability** shows each room for a chosen date. The condition shown
  is always the current one.
- **Admins:** use **Room types** and **Add room**. Rooms are deactivated, never deleted.
- **Maintenance** has no end date: the room cannot be booked for any date until it ends. The system
  lists the room's bookings first, so you can move or cancel them. When maintenance ends, choose
  **End maintenance (needs cleaning)**.

## Guests

Search by name or phone number. Part of the number works; if it was saved with a country code,
leave out the leading 0. Select a guest to edit them; the clock button shows their reservation
history. Record identification only if the hotel needs it. Guests cannot be deleted.

## Making a reservation

1. **Reservations → New reservation**.
2. Choose the dates, then **Show available rooms**. The check-out day is free for the next guest.
3. Choose a room.
4. Search for the guest, or press **New guest**.
5. Check the **Agreed nightly rate** and total, then **Confirm reservation**.

The agreed rate stays with the booking even if the room's price changes. If someone else books the
room first, the system tells you and shows the rooms still free.

**Change or cancel** (only before check-in): open the reservation, then **Edit** or
**Cancel reservation**. For a guest who does not come, cancel and note the reason. There are no
cancellation fees; money already paid shows as a refund due.

## Online bookings

A booking made by a guest online is marked **Online booking** and **Awaiting approval**. It already
holds the room, but **Check in** is refused until a manager or receptionist approves it. Open it and press
**Approve**, or **Reject** with a reason (which cancels it). A booking paid in full is approved
automatically. Awaiting bookings are on the dashboard under **Needs attention**, and in
**Reservations** under the **Awaiting approval** filter.

## Check-in

Open the reservation and press **Check in**. This is possible from the arrival date until the day
before check-out, when the room is clean and the previous guest has left.

- **Arriving early:** first change the dates with **Edit**.
- **Arriving late:** nights are charged from the booked date. To waive the missed nights, change the
  arrival date **before** checking in.

**Check carefully:** a check-in cannot be undone, and a checked-in guest cannot be moved to
another room.

## During the stay

**Extend stay** moves the check-out date later at the same rate, if the room is free. If a guest is
past their check-out date, extra nights are charged **only if you extend first**.

## Bill additions

Extras such as room service, restaurant, minibar, laundry, spa and transport go on the guest's bill
from **Additions**, which receptionists and employees see (managers can use it too).

1. Open **Additions**. Every room with a guest checked in is a card, with the extras so far.
2. Press the room, then choose a **category**. The **Quick picks** fill in a usual description and
   price; change either if needed.
3. Set the quantity and press **Add charge**.

Additions can only be made while the guest is checked in. A wrong entry is not deleted: a manager
opens the reservation and presses the block icon beside it, with a reason. The item stays on the
bill, struck through. Extras are added to the room charge in the balance, at check-out and in
the reports.

## Check-out

1. Open the reservation and press **Check out**.
2. Read the nights charged and the final amount. Leaving early charges the nights stayed, at least
   one. Each new day starts at midnight, hotel time.
3. If money is still owed, collect it first from **Payments**, or tick the box to confirm the guest
   is leaving with a balance.
4. Press **Confirm check-out**.

The room becomes dirty, unless it is under maintenance.

## Payments

Open a reservation and press **Payments** to see the charge, what is paid and what is left.

- **Record payment:** amount, method (cash, card, bank transfer, other), date. It cannot exceed
  the balance. This only records money you received; it does not charge a card.
- **Pay online** (if set up): choose the gateway and amount, then **Create payment link**. The guest
  scans the QR code, or pays in a browser. Wait for the system to show the payment: **the guest's
  "thank you" page is not proof.** While a link is open you cannot record another payment or
  cancel the reservation; use **Cancel link** if the guest will pay another way.
- A cancelled **MyFatoorah** link can still be paid. Tell the guest not to use it.
- A **CHECK THIS** warning means the gateway reports something that does not match. Nothing was
  recorded; ask an admin to check the gateway's portal.

**Corrections (admins).** Payments are never edited or deleted.

- **Reverse:** the entry was a mistake and the money was never received.
- **Refund:** money was given back. **The system does not send money.** Return it first (for online
  payments, in the gateway's portal), then record the refund with its reference.

## Booking online (guests)

1. On the sign-in page press **New guest? Create an account**. Enter your name, phone number and a
   username and password.
2. In **Book**, choose your dates. Each card is a kind of room with its price per night and total.
3. Press **Book now**, check the summary, add any special requests and confirm.
4. **My stays** lists your bookings. A booking shows **Awaiting approval** until the hotel confirms
   it. You can cancel it there before arrival. Payment is at the hotel, by cash, card or bank transfer.

## Reports (admins)

- **Revenue** is what completed stays came to (room nights plus extras), by check-out date, paid or not.
- **Payments received** is money that moved, by payment date. Net = received − refunds − reversals.
- The two are different and are not added together. A future booking is neither.
- **Open balances** shows what is unpaid or to be refunded **now**, whatever dates you choose.

## Settings (admins)

- **Hotel:** names, time zone, currency. The currency locks after the first reservation.
- **Online payments:** switch gateways on or off. **TEST MODE** means no real money moves.
- **Users:** add staff, change roles, deactivate, or reset a password. Changing someone's access
  signs them out. You cannot change your own role.
