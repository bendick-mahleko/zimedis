$ErrorActionPreference = 'Stop'
$rehearsalId = [Guid]::NewGuid().ToString('N').Substring(0, 12)
$rehearsalNetwork = "zimedis-drill-$rehearsalId"
$primary = "$rehearsalNetwork-primary"
$standby = "$rehearsalNetwork-standby"
$image = 'postgis/postgis:16-3.4'
$database = 'zimedis_drill'
$password = [Guid]::NewGuid().ToString('N')
$created = [System.Collections.Generic.List[string]]::new()
$networkCreated = $false

function Invoke-DrillDocker {
    $result = & docker @args
    if ($LASTEXITCODE -ne 0) { throw "Docker drill step failed ($($args[0]))." }
    return $result
}

function Wait-DrillResult([string]$Container, [string]$Query, [string]$Expected) {
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds(50)
    while ([DateTimeOffset]::UtcNow -lt $deadline) {
        $result = & docker exec $Container psql -X -At -h 127.0.0.1 -U postgres -d $database -c $Query 2>$null
        if ($LASTEXITCODE -eq 0 -and $result -eq $Expected) { return }
        $state = & docker inspect --format '{{ .State.Status }}' $Container
        if ($state -eq 'exited') { break }
        Start-Sleep -Seconds 1
    }
    & docker logs --tail 12 $Container | Write-Host
    throw "The disposable drill database did not reach the expected state ($Container)."
}

try {
    Invoke-DrillDocker network create --internal --label "zimedis.recovery=$rehearsalId" $rehearsalNetwork | Out-Null
    $networkCreated = $true
    Invoke-DrillDocker run -d --name $primary --label "zimedis.recovery=$rehearsalId" --network $rehearsalNetwork -e "POSTGRES_PASSWORD=$password" -e "PGPASSWORD=$password" -e "POSTGRES_DB=$database" $image | Out-Null
    $created.Add($primary)
    Wait-DrillResult $primary 'SELECT 1' '1'
    $prepare = "CREATE ROLE drill_replication LOGIN REPLICATION PASSWORD '$password'; CREATE TABLE drill_marker (id integer PRIMARY KEY, created_at timestamptz NOT NULL DEFAULT clock_timestamp()); INSERT INTO drill_marker(id) VALUES(1);"
    Invoke-DrillDocker exec $primary psql -X -U postgres -d $database -v ON_ERROR_STOP=1 -c $prepare | Out-Null
    Invoke-DrillDocker exec $primary sh -c 'printf "%s\n" "host replication drill_replication 0.0.0.0/0 scram-sha-256" >> "$PGDATA/pg_hba.conf"' | Out-Null
    Invoke-DrillDocker exec $primary psql -X -U postgres -d $database -Atc 'SELECT pg_reload_conf()' | Out-Null

    $restore = [System.Diagnostics.Stopwatch]::StartNew()
    Invoke-DrillDocker exec $primary pg_dump -U postgres -d $database -Fc -f /tmp/zimedis-drill.dump | Out-Null
    Invoke-DrillDocker exec $primary pg_restore -l /tmp/zimedis-drill.dump | Out-Null
    Invoke-DrillDocker exec $primary createdb -U postgres zimedis_drill_restored | Out-Null
    Invoke-DrillDocker exec $primary pg_restore -U postgres --exit-on-error -d zimedis_drill_restored /tmp/zimedis-drill.dump | Out-Null
    $restored = Invoke-DrillDocker exec $primary psql -X -At -U postgres -d zimedis_drill_restored -c 'SELECT count(*) FROM drill_marker WHERE id=1'
    if ($restored -ne '1') { throw 'The restored marker is missing.' }
    $restore.Stop()

    $standbyCommand = "mkdir -m 700 /tmp/standby && pg_basebackup -h $primary -D /tmp/standby -U drill_replication -R -X stream --checkpoint=fast && exec postgres -D /tmp/standby"
    Invoke-DrillDocker run -d --name $standby --label "zimedis.recovery=$rehearsalId" --network $rehearsalNetwork --user postgres -e "PGPASSWORD=$password" --entrypoint sh $image -c $standbyCommand | Out-Null
    $created.Add($standby)
    Wait-DrillResult $standby 'SELECT pg_is_in_recovery()' 't'
    Invoke-DrillDocker exec $primary psql -X -U postgres -d $database -v ON_ERROR_STOP=1 -c 'INSERT INTO drill_marker(id) VALUES(2)' | Out-Null
    Wait-DrillResult $standby 'SELECT max(id) FROM drill_marker' '2'

    $failover = [System.Diagnostics.Stopwatch]::StartNew()
    Invoke-DrillDocker stop --time 2 $primary | Out-Null
    $promoted = Invoke-DrillDocker exec $standby psql -X -At -U postgres -d $database -c 'SELECT pg_promote(true,30)'
    if ($promoted -ne 't') { throw 'Promotion did not complete.' }
    $insert = 'WITH written AS (INSERT INTO drill_marker(id) VALUES(3) RETURNING id) SELECT count(*) FROM written'
    $marker = Invoke-DrillDocker exec $standby psql -X -At -U postgres -d $database -v ON_ERROR_STOP=1 -c $insert
    if ($marker -ne '1') { throw 'The promoted database did not accept a write.' }
    Wait-DrillResult $standby 'SELECT count(*) FROM drill_marker WHERE id IN (1,2,3)' '3'
    $failover.Stop()

    [ordered]@{
        exercisedAt = [DateTimeOffset]::UtcNow.ToString('o')
        environment = 'isolated-local-docker-drill'
        restoreVerified = $true
        failoverVerified = $true
        observedMarkerLoss = 0
        restoreSeconds = [Math]::Ceiling($restore.Elapsed.TotalSeconds)
        failoverSeconds = [Math]::Ceiling($failover.Elapsed.TotalSeconds)
    } | ConvertTo-Json
} finally {
    foreach ($container in $created) {
        $label = & docker inspect --format '{{ index .Config.Labels "zimedis.recovery" }}' $container 2>$null
        if ($LASTEXITCODE -eq 0 -and $label -eq $rehearsalId) { & docker rm -f -v $container | Out-Null }
    }
    if ($networkCreated) {
        $label = & docker network inspect --format '{{ index .Labels "zimedis.recovery" }}' $rehearsalNetwork 2>$null
        if ($LASTEXITCODE -eq 0 -and $label -eq $rehearsalId) { & docker network rm $rehearsalNetwork | Out-Null }
    }
}
