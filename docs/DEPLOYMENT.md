# Deploying GUEST for real use

As installed, GUEST listens only on the computer it runs on, over plain HTTP. **Do not just open
those ports to the network:** passwords and guest details would travel unencrypted. Use HTTPS.

This guide uses [Caddy](https://caddyserver.com), which obtains and renews certificates by itself.

## What you need

- A server that stays on, with Docker, set up as in [INSTALL.md](INSTALL.md).
- A domain name pointing to it, with ports 80 and 443 reachable, so Caddy can get a certificate.
  A hotel using GUEST only on its own network needs a different certificate arrangement (for
  example Caddy's `tls internal`, with its root certificate installed on every device). That
  arrangement is not covered or tested here.
- A firewall that allows only 80, 443 and your administration access.

## Steps

1. Install Caddy on the server itself (not in this compose file).
2. Copy the examples and put your domain in both:

       cp deploy/Caddyfile.example deploy/Caddyfile
       cp deploy/config.example.json deploy/config.json
       chmod 644 deploy/config.json

3. In `.env`:

       CORS_ALLOWED_ORIGINS=https://hotel.example.com
       DASHBOARD_CONFIG_FILE=./deploy/config.json
       PAYMENT_RETURN_BASE_URL=https://hotel.example.com
       PAYMENT_RETURN_BIND=127.0.0.1
       FORWARD_HEADERS_STRATEGY=native

4. Start GUEST (`docker compose up -d --build`), then load `deploy/Caddyfile` into Caddy.
5. From another device, open `https://hotel.example.com`, sign in, and check that
   `http://your-server:8083` is **not** reachable.

## About `FORWARD_HEADERS_STRATEGY=native`

Behind a proxy, every request reaches the API from the proxy. With this setting the API takes
the visitor's address from `X-Forwarded-For`, so the sign-in limit applies per visitor instead of
to everyone at once. It is safe **only if** the proxy replaces that header (Caddy does by default)
and the API's port is not reachable by anyone else (the compose file binds it to 127.0.0.1).
Anyone who can reach the API directly could otherwise fake their address. Programs on the server
itself can still do this.

If you use a different proxy, make it **overwrite** the header, not append what the visitor sent.

## Online payments in production

Test with each gateway's test account first. Then put the live keys in `.env`, set
`PAYMENTS_LIVE_MODE=true`, run `docker compose up -d`, and make one small real payment and refund.
Check both in the gateway's portal.

## Backups

    scripts/backup.sh                          # writes backups/guest-<time>.sql.gz

Run it every day, for example from cron (`crontab -e`):

    30 3 * * * cd /path/to/guest && scripts/backup.sh >> backups/backup.log 2>&1

(`mkdir -p backups` first, so the log has somewhere to go.)

The script does not delete old backups or copy them elsewhere. **Copy them to another machine**,
protected: they contain guests' personal data and password hashes. Decide how long to keep them.
Keep a safe copy of `.env` too.

To restore (this **replaces** the database, after making one more backup):

    scripts/restore.sh backups/guest-YYYYMMDD-HHMMSS.sql.gz

Practise a restore on a spare machine before you need one.

## Before going live

- [ ] Admin password changed; `ADMIN_*` empty in `.env`; every user has their own account
- [ ] Time zone and currency correct
- [ ] HTTPS works; ports 3309, 8083, 8084, 8085 are closed to the network
- [ ] No sample data
- [ ] Daily backup running, copied elsewhere, and a restore tried
- [ ] `docker compose logs api` shows no errors
- [ ] The server's clock is synchronised (`timedatectl`)
- [ ] Docker and Caddy start at boot; the services come back after a reboot
- [ ] Online payments tested, or left switched off

## Limits

- Run **one** API instance: the sign-in limit is kept in its memory and it checks payment links.
- One hotel per installation.
- Logs go to Docker; set Docker's log rotation so they do not fill the disk.
