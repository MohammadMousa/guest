# Installing GUEST

This installs GUEST on one Linux computer, used from that computer. For use by other computers or
tablets, or over the internet, continue with [DEPLOYMENT.md](DEPLOYMENT.md).

## 1. What you need

- Docker with Compose v2 (`docker compose version`).
- Flutter 3.44 or newer (`flutter --version`), to build the dashboard.
- `git`, `openssl`, and `python3` (only for the optional sample data).
- Free ports 3309, 8083, 8084 and 8085.
- An internet connection while installing. The running app needs none, except for online payments.

Java and MySQL do **not** need to be installed: both run in Docker.

## 2. Get the two projects side by side

    some-folder/
    ├── guest/              backend, database, these documents
    └── guest_dashboard/    web app

The folder names matter: `guest/docker-compose.yml` serves `../guest_dashboard/build/web`.

## 3. Settings

    cd guest
    cp .env.example .env
    chmod 600 .env

Open `.env` and fill in:

| Setting | Value |
|---|---|
| `DB_PASSWORD`, `DB_ROOT_PASSWORD` | Two different values from `openssl rand -hex 16` |
| `ADMIN_USERNAME`, `ADMIN_PASSWORD` | The first admin account; password of 8 characters or more |

Leave the rest as it is. Online payments are optional and can be added later.

## 4. Build and start

    cd ../guest_dashboard
    ./scripts/build-web.sh
    cd ../guest
    docker compose up -d --build

The first run downloads images and libraries and takes several minutes. Check it:

    docker compose ps                          # four services, all "Up"
    curl http://localhost:8083/api/health      # {"status":"UP"}

The API may need a few seconds after starting. On the very first start it can answer before the
admin account has been saved; if signing in fails at once, wait half a minute and try again.

## 5. First sign-in

1. Open <http://localhost:8084> and sign in with the admin account.
2. Change the password: account menu (top corner), **Change password**.
3. Remove the values of `ADMIN_USERNAME` and `ADMIN_PASSWORD` from `.env`, then run
   `docker compose up -d`.
4. In **Settings**, set the hotel name, **time zone** and **currency**.
   The currency cannot be changed after the first reservation.
5. In **Settings → Users**, give each member of staff their own account.
6. In **Rooms**, add room types, then rooms.

## Sample data (training installations only)

On a **new, empty** installation you can add made-up data to try things out:

    cd guest
    python3 scripts/seed_demo.py

It also creates a receptionist (`reception`), an employee (`restaurant`) and a guest (`omar.khalil`)
whose booking waits for approval, all with the password `Guest@2026!`. It cannot be removed
afterwards, so never run it where real records will be kept. It refuses to run if rooms, guests or reservations already exist. To start over on a training installation,
`docker compose down -v` **erases the whole database**; then run `docker compose up -d` again,
with the admin values back in `.env`.

## Updating

    cd guest && scripts/backup.sh
    # update the code of both projects, then:
    cd ../guest_dashboard && ./scripts/build-web.sh
    cd ../guest && docker compose up -d --build && docker compose restart dashboard

Database changes are applied automatically when the API starts. Staff should reload the page.

## Stopping

`docker compose down` stops GUEST and **keeps** the data. Services start again by themselves after
a reboot if they were running and Docker starts at boot.

## If something is wrong

| Symptom | Check |
|---|---|
| "Cannot reach the server" | `docker compose ps`, then `docker compose logs api` |
| Cannot sign in on a new installation | `docker compose logs api` shows whether the first admin was created. It is created only while there are no users |
| "Too many failed attempts" | Wait 15 minutes, or `docker compose restart api` |
| A port is already in use | Another program uses 3309, 8083, 8084 or 8085 |
| The dashboard did not change after an update | Rebuild it, restart `dashboard`, reload the page |
| A gateway shows "Not set up on the server" | Its settings in `.env`, then `docker compose up -d` |
| `payment-return` does not start | `PAYMENT_RETURN_BIND` must be an address this computer has now |
