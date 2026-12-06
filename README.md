# GUEST: backend

REST API for the GUEST hotel management system. The admin web app is in `../guest_dashboard`.

Java 21, Spring Boot 4.1, JDBC, MySQL 8, Flyway.

**Demo video:** https://youtu.be/psd69Ijl9YU · screenshots are in the
[dashboard README](../guest_dashboard/README.md).

Documents: [installation](docs/INSTALL.md) · [deployment and backups](docs/DEPLOYMENT.md) ·
[user guide](docs/USER_GUIDE.md) · [دليل الاستخدام](docs/USER_GUIDE.ar.md)

## Run

In short (details in [docs/INSTALL.md](docs/INSTALL.md)):

1. `cp .env.example .env`, then fill in the passwords and the first admin account.
2. `../guest_dashboard/scripts/build-web.sh`
3. `docker compose up -d --build`
4. Open http://localhost:8084.

| Service | Address (this machine only) |
|---|---|
| Dashboard | http://localhost:8084 |
| API | http://localhost:8083 |
| MySQL | localhost:3309 |
| Payment return page | port 8085, on `PAYMENT_RETURN_BIND` (localhost unless set to a LAN address) |

## Test

`mvn test` (needs Docker: the tests start their own MySQL).

## API so far

| Method and path | Who |
|---|---|
| `GET /api/health`, `POST /api/auth/login`, `POST /api/auth/sign-up` (creates a GUEST account) | anyone |
| `GET /api/auth/me`, `POST /api/auth/logout`, `POST /api/auth/password` | signed in |
| `GET /api/settings` | signed in |
| `GET /api/rooms`, `GET /api/room-types` | all staff roles |
| `PUT /api/settings` | Admin |
| `POST /api/rooms`, `PUT /api/rooms/{id}` | Admin |
| `POST /api/room-types`, `PUT /api/room-types/{id}` | Admin |
| `POST /api/rooms/{id}/status` | Admin; Receptionist only for DIRTY to CLEAN |
| `GET /api/availability?checkIn=&checkOut=`, `GET /api/availability/overview?date=` | all roles; guest names hidden from Viewer |
| `GET /api/reservations?status=&q=&guestId=&roomId=&from=&to=`, `GET /api/reservations/{id}` | Admin, Receptionist |
| `POST /api/reservations`, `PUT /api/reservations/{id}`, `POST /api/reservations/{id}/cancel` | Admin, Receptionist |
| `GET /api/rooms/{id}/reservations` (open bookings of a room) | Admin |
| `POST /api/reservations/{id}/check-in`, `.../extend` | Admin, Receptionist; check-in is refused while an online booking awaits approval |
| `POST /api/reservations/{id}/approve` (reject = cancel with a reason); `awaitingApproval=true` filter on the list | Admin, Receptionist |
| `GET`, `POST /api/reservations/{id}/check-out` (quote, then confirm) | Admin, Receptionist |
| `GET /api/guests?q=&page=&size=`, `GET /api/guests/{id}` | Admin, Receptionist |
| `POST /api/guests`, `PUT /api/guests/{id}` | Admin, Receptionist |
| `GET /api/reservations/{id}/payments`, `GET /api/payments?from=&to=&method=` | Admin, Receptionist |
| `POST /api/reservations/{id}/payments` | Admin, Receptionist |
| `POST /api/payments/{id}/reverse`, `.../refund` | Admin |
| `POST /api/reservations/{id}/payment-links`, `GET /api/payment-links/{id}`, `POST .../check`, `.../cancel` | Admin, Receptionist |
| `GET /api/payment-gateways` | Admin, Receptionist |
| `PUT /api/payment-gateways/{STRIPE|MYFATOORAH}` | Admin |
| `GET /api/in-house`, `GET /api/charges?reservationId=&from=&to=` (bill additions) | Admin, Receptionist, Employee |
| `POST /api/reservations/{id}/charges` (only while checked in; `requestKey` makes it safe to retry) | Admin, Receptionist, Employee |
| `POST /api/charges/{id}/void` (once, with a reason, only while checked in) | Admin |
| `GET /api/portal/hotel`, `GET /api/portal/offers?checkIn=&checkOut=`, `POST /api/portal/reservations` | Guest |
| `GET /api/portal/reservations`, `POST /api/portal/reservations/{id}/cancel` (own bookings only) | Guest |
| `GET /api/dashboard` | all roles; guest lists hidden from Viewer, payment alerts from roles without payments |
| `GET /api/reports/financial?from=&to=`, `.../completed-stays`, `.../balances` | Admin |
| `GET /api/users`, `POST /api/users`, `PUT /api/users/{id}`, `POST /api/users/{id}/password` | Admin |

Send the token as `Authorization: Bearer <token>`.
Errors are `{"code": "...", "message": "...", "fields": {...}}`; the dashboard translates `code`.

## Data rules

- Rooms and users are deactivated, never deleted. Guests cannot be deleted.
- Money is a whole number of the currency's smallest unit (`defaultPriceMinor`: 25000 is 250.00 SAR).
- The default currency is SAR and the default time zone Asia/Riyadh; change both in Settings.
  Changing currency does not convert rates. Once rooms exist, the new currency needs the same decimals.
  The currency cannot change at all once any reservation exists, including a cancelled one.
- Room condition (CLEAN, DIRTY, MAINTENANCE) is separate from occupancy.
- Edits to rooms, room types, guests and settings send `version`; an outdated one gets `STALE_DATA`.
- A phone search matches part of the stored digits, so `050...` does not find `+966 50...`.
  Arabic spelling variants are not normalized in name search.

## Booking rules

- A stay is `[checkIn, checkOut)`. Only RESERVED and CHECKED_IN reservations block a room.
- A guest still checked in after the check-out date keeps the room through today (hotel time zone).
- New bookings cannot start in the past, last at most 365 nights, and start at most 2 years ahead.
- Maintenance and deactivated rooms cannot be newly booked. Dirty rooms can.
  Maintenance has no end date, so it blocks all dates until the room's condition changes.
- The agreed nightly rate is stored on the reservation. The server calculates the total.
- Only RESERVED reservations can be edited or cancelled. No-shows are cancelled with a reason.

## Check-in and check-out

- Check-in: from the check-in date until the day before check-out, into an active, CLEAN room with
  no checked-in guest. The database also enforces one checked-in guest per room.
- A checked-in stay can only be extended or checked out. There is no undo, room move or early
  shortening (checkout does the shortening).
- Final charge = agreed rate × nights from the **booked** check-in date to today (hotel time),
  at least 1 and at most the booked nights. To waive nights missed by a late arrival, change the
  check-in date before checking in.
- An overdue stay is charged for extra nights only after it is extended.
- Checkout sends `expectedTotalMinor`; if the charge has changed, nothing is saved.
- Booked dates and total are kept; the result is in `stayed.chargedNights` and `stayed.finalTotalMinor`.
  **Step 5 and reports must use the final total for checked-out stays.**
- Checkout makes the room DIRTY, except that a room under MAINTENANCE stays that way.

## Money

- Charge: 0 if cancelled (no cancellation fees), the final total once checked out, else the booked total.
  Paid = sum of `payments` rows. Balance = charge - paid; negative means money is owed back.
  `ReservationLedger` is the only definition. **Reports must count revenue and payments separately.**
- `payments` is append-only: the application never updates or deletes a row. The database itself
  does not forbid it, so do not edit the table by hand.
- A REVERSAL cancels a mistaken manual record in full (the money never arrived). A REFUND records
  money already given back, partly or fully. Both need a reason and an admin.
- **GUEST never sends money back.** Refund online payments in the gateway's portal, then record the
  refund with the portal's reference.
- A manual payment cannot exceed the balance. Check-out with a balance is allowed after confirmation.

## Online payments

Set up in `.env` (see `.env.example`), then switch on under Settings. With `PAYMENTS_LIVE_MODE=false`,
live Stripe keys and live MyFatoorah addresses are refused.

- The guest pays on the gateway's page, in a browser or by QR code.
- Money is recorded only when the gateway reports the link paid with the same amount, currency and
  reference. A mismatch becomes NEEDS_REVIEW and records nothing.
- There are no webhooks: the API asks the gateway every few seconds. It runs inside the API, so
  payments are confirmed only while the API is running. Assumes one API instance.
- One open link per reservation. While open, manual payments and cancellation are blocked.
- Links last 31 minutes in GUEST. **Cancelling or expiring a MyFatoorah link does not switch it off
  there**, so GUEST keeps checking it for 7 days. Money that arrives is recorded, even if it overpays.
  Payment after those 7 days is not detected: reconcile with the gateway's portal.
- Stripe is limited to SAR, AED, QAR, EGP, USD, EUR and GBP. MyFatoorah needs the hotel currency to
  equal `MYFATOORAH_ACCOUNT_CURRENCY`.
- The gateway code is tested only against a fake gateway built from their documentation.
  **Test with each gateway's test account before real use.**

## Dashboard and reports

- Every figure is calculated from the records when asked; nothing is stored in advance.
- **Revenue** is the final total of checked-out stays, by check-out day. **Payments** are `payments`
  rows by payment date: net = received - refunds - reversals. A reversal dated after its payment can
  make a later period negative. Bookings that are not completed count as neither.
- Date ranges include both days, cover up to 366 days and default to this month so far.
- Balances are as of now, whatever the dates: owed by departed guests, unpaid by staying guests,
  unpaid on future bookings (not yet owed) and refunds due. They are never netted together.
- Check-out days use the hotel's **current** time zone, so changing it can move past revenue
  to a different day.
- Arrivals today: not cancelled, with check-in today. Departures: still due out today, plus everyone
  who checked out today. Earlier unfinished ones are listed as overdue.
- `hotelTime` is the time on the hotel's clock (`"HH:mm"`), and each listed booking has
  `createdMinutesAgo` (whole minutes, never negative). Neither depends on the browser's clock.
- Available: no checked-in guest and no booking tonight, and not under maintenance.
  "Ready now" is the clean part of that.

## Preventing double booking

MySQL cannot forbid overlapping date ranges, so the database does not enforce this by itself.
**Every write to `reservations` must go through `ReservationService`**, which locks the room row,
checks for overlap and saves in one `READ_COMMITTED` transaction. Both the lock and the isolation
level are needed: the concurrency tests in `ReservationTest` fail without either one.
Do not insert or change reservation dates or rooms directly in the database.
Check-in, extension and checkout follow the same rule.

## Security rules

- Every controller method needs `@PublicEndpoint`, `@SignedIn` or `@Requires(permission)`.
  A method with none of them is refused for everyone.
- Role permissions are defined in `auth/Role.java`. Viewers cannot see guest details or money.
- Staff accounts are created by the manager; the first admin comes from `.env`. The only public
  sign-up creates a GUEST account, which can book online and see only its own bookings.
- Roles: ADMIN (shown as Manager), RECEPTIONIST, EMPLOYEE (add bill items only), VIEWER and GUEST.
  Online bookings stay RESERVED and hold the room, but check-in is refused until a manager approves
  them, or the booking is paid in full.
- Sessions end after 12 idle hours or 7 days. Only token hashes are stored.
- Sign-in: 5 failures lock a username, and 30 lock an IP address, for 15 minutes.
  Counts are in memory, so they assume one API instance and reset on restart.
  Someone can lock another person's username by guessing on purpose.
- `X-Forwarded-For` is ignored unless `FORWARD_HEADERS_STRATEGY=native`, which is only safe
  behind a proxy that replaces the header (docs/DEPLOYMENT.md).

## Network use

As installed, GUEST serves plain HTTP to this computer only. Follow
[docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) before using it from anywhere else.
