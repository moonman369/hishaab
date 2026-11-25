# Restoring a backup

Backups are `hishaab-<UTC time>.dump.age` files in object storage: a `pg_dump` encrypted with your **age public key**.
Only the **private key** opens them. Keep it off the VM, in two places. **Without it every backup is useless.**

## One-time setup
1. On your own computer: `age-keygen -o hishaab-backup.key`. Store that file safely; put its `age1...` line in
   `BACKUP_AGE_RECIPIENT` on the VM.
2. Run one backup now: `docker compose --env-file /opt/hishaab/hishaab.env -f infra/docker-compose.yml exec backup backup.sh`
3. Do the test restore below once before go-live (R-090-4), then monthly.

Define this once per shell (`DC`), on the VM, in the repo folder:

```bash
DC="docker compose --env-file /opt/hishaab/hishaab.env -f infra/docker-compose.yml"
```

## Test restore (changes nothing live)
Copy the key to the VM for the test only, readable by the container user (uid 70): `sudo install -o 70 -m 400 hishaab-backup.key /tmp/hb.key`

```bash
$DC exec postgres createdb -U hishaab restore_test
$DC run --rm -e PGDATABASE=restore_test -v /tmp/hb.key:/run/key:ro backup restore.sh latest /run/key
for t in raw_message transaction user_override investment category_rule; do
  for d in hishaab restore_test; do
    echo "$t $d: $($DC exec -T postgres psql -U hishaab -d $d -Atc "SELECT count(*) FROM $t")"
  done
done
$DC exec postgres dropdb -U hishaab restore_test
sudo shred -u /tmp/hb.key
```
The counts match, apart from messages that arrived after the backup.

## Real restore (VM lost, or the database is damaged)
1. Set up the VM and `/opt/hishaab/hishaab.env` again. `$DC up -d --wait postgres`
2. Damaged database on the same VM: `$DC stop backend`, then **keep the old data**:
   `$DC exec postgres psql -U hishaab -d postgres -c "ALTER DATABASE hishaab RENAME TO hishaab_broken"` and
   `$DC exec postgres createdb -U hishaab hishaab`
3. Copy the key as above, then: `$DC run --rm -v /tmp/hb.key:/run/key:ro backup restore.sh latest /run/key`
   (or a file name instead of `latest`; list them with `$DC run --rm backup sh -c 'rclone lsf "$BACKUP_DEST"'`)
4. `$DC up -d --wait`, check `https://api.hishaab.moonman.in/actuator/health`, sign in, compare the latest transactions.
5. `sudo shred -u /tmp/hb.key`. The phone re-uploads newer SMS by itself; re-sending is harmless.

`restore.sh` refuses to write into a database that already has tables.
