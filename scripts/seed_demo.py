#!/usr/bin/env python3
"""Fills an EMPTY installation with made-up sample data, for training and trying GUEST out.

Do not run this on the hotel's real system: reservations, guests and payments cannot be deleted,
and the first reservation locks the currency. It refuses to run if there is any data already.

    python3 scripts/seed_demo.py                      # asks for the admin username and password
    python3 scripts/seed_demo.py --api http://localhost:8083

Everything goes through the API, so the same rules apply as in the app.
"""
import argparse, datetime, getpass, json, os, sys, urllib.error, urllib.request, uuid

parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
parser.add_argument("--api", default="http://localhost:8083")
parser.add_argument("--yes", action="store_true", help="do not ask for confirmation")
args = parser.parse_args()
token = None


def call(method, path, body=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = None if body is None else json.dumps(body).encode()
    try:
        request = urllib.request.Request(args.api.rstrip("/") + path, data, headers, method=method)
        with urllib.request.urlopen(request, timeout=30) as response:
            text = response.read()
    except urllib.error.HTTPError as error:
        sys.exit(f"{method} {path} failed: {error.code} {error.read().decode(errors='replace')}")
    except urllib.error.URLError as error:
        sys.exit(f"Cannot reach {args.api}: {error.reason}")
    return json.loads(text) if text else None


username = os.environ.get("SEED_USERNAME") or input("Admin username: ")
password = os.environ.get("SEED_PASSWORD") or getpass.getpass("Admin password: ")
token = call("POST", "/api/auth/login", {"username": username, "password": password})["token"]

existing = (len(call("GET", "/api/rooms?includeInactive=true")) + len(call("GET", "/api/room-types"))
            + call("GET", "/api/guests")["total"] + call("GET", "/api/reservations")["total"])
if existing:
    sys.exit("This installation already has data. Nothing was changed.")
if not args.yes:
    print(f"This adds sample data to {args.api}. It cannot be removed afterwards.")
    if input('Type "demo" to continue: ') != "demo":
        sys.exit("Nothing changed.")

settings = call("GET", "/api/settings")
currency, unit = settings["currencyCode"], 10 ** settings["currencyDecimals"]
today = datetime.date.fromisoformat(settings["today"])
day = lambda offset: (today + datetime.timedelta(days=offset)).isoformat()

types = [call("POST", "/api/room-types", {"nameEn": en, "nameAr": ar})
         for en, ar in (("Single", "مفردة"), ("Double", "مزدوجة"), ("Suite", "جناح"))]
rooms = {}
for number, kind, capacity, price in (("101", 0, 1, 220), ("102", 0, 1, 220), ("103", 1, 2, 320),
                                      ("104", 1, 2, 320), ("201", 1, 2, 340), ("202", 2, 4, 750)):
    rooms[number] = call("POST", "/api/rooms", {
        "roomNumber": number, "roomTypeId": types[kind]["id"], "capacity": capacity,
        "defaultPriceMinor": price * unit, "currencyCode": currency})

guests = [call("POST", "/api/guests", {"fullName": name, "phone": phone})["id"] for name, phone in (
    ("Demo Guest One", "0500000001"), ("Demo Guest Two", "0500000002"), ("نزيل تجريبي أول", "0500000003"),
    ("نزيلة تجريبية ثانية", "0500000004"), ("Demo Guest Five", "0500000005"))]


def book(room, guest, start, end):
    return call("POST", "/api/reservations", {
        "guestId": guests[guest], "roomId": rooms[room]["id"], "checkIn": day(start), "checkOut": day(end),
        "nightlyRateMinor": rooms[room]["defaultPriceMinor"], "currencyCode": currency, "notes": "Sample data"})


def pay(reservation, amount, method):
    call("POST", f"/api/reservations/{reservation['id']}/payments", {
        "amountMinor": amount, "currencyCode": currency, "method": method, "requestKey": uuid.uuid4().hex})


def check_in(reservation):
    return call("POST", f"/api/reservations/{reservation['id']}/check-in", {"version": reservation["version"]})


# A completed stay, partly paid. It leaves room 101 needing cleaning.
done = check_in(book("101", 0, 0, 1))
quote = call("GET", f"/api/reservations/{done['id']}/check-out")
call("POST", f"/api/reservations/{done['id']}/check-out", {
    "expectedTotalMinor": quote["finalTotalMinor"], "expectedBalanceMinor": quote["balanceMinor"],
    "version": quote["version"]})
pay(done, 100 * unit, "CASH")

staying = check_in(book("103", 1, 0, 3))      # staying now
pay(staying, 320 * unit, "CARD")
book("104", 2, 0, 2)                           # arriving today
pay(book("202", 3, 3, 6), 500 * unit, "BANK_TRANSFER")   # a deposit on a future booking
cancelled = book("201", 4, 5, 7)
call("POST", f"/api/reservations/{cancelled['id']}/cancel", {"reason": "Plans changed", "version": 0})
maintenance = next(r for r in call("GET", "/api/rooms") if r["roomNumber"] == "102")
call("POST", f"/api/rooms/{maintenance['id']}/status", {"status": "MAINTENANCE", "version": maintenance["version"]})

print("Sample data added: 6 rooms, 5 guests, 5 reservations and 3 payments.")
