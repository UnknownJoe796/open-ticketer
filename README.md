# Open Ticketer

An open-source alternative to services like Ticket Master.

## Features

- Sell tickets online for events with a link
    - Not included yet: Picking a seat
    - Purchasing goes through Stripe
    - Tickets are sent over email and a single QR code for a group
      - Can contain multiple entries
- Scan tickets with any smartphone device
    - Responds with:
        - who the ticket is for
    - Check off the individuals as they're admitted
- Transfer your tickets
  - Accounts with a high number of transfers are flagged
- Organization management
    - Manage users (including who can scan tickets)
    - Manage events

## Development

Library versions come from the Lightning Kite stack catalog, chosen in `settings.gradle.kts`.

| Module | What it is |
|---|---|
| `shared` | Models and endpoint types |
| `server` | Lightning Server backend, including its Terraform |
| `apps` | The KiteUI app: web, plus the code behind the mobile apps |
| `apps-android`, `apps-ios` | The mobile app shells |
| `integration-tests` | Runs the app's pages against an in-process server |

```bash
./gradlew :server:dev                              # prepare the database and run the server
./gradlew :apps:jsViteDev                          # run the web app
./gradlew :server:generateSdk                      # after changing an endpoint
./gradlew :server:test :integration-tests:test     # all tests; Stripe is faked
```

To run the server outside AWS, run its `predeploy` command before `serve`, on the first start and after every update.
It creates the first admin.  `dev` does both.  (The Terraform deployment runs `predeploy` itself.)

To sell tickets, an organization needs its Stripe key and webhook secret (Configure Stripe in the app),
and an event whose ID is the Stripe product.  Buyers then use the link shown on the event.
