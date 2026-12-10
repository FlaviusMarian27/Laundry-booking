# Smoke test pentru core-service (aplicatia trebuie sa ruleze pe $BaseUrl).
# Rulare, din folderul scriptului:
#   powershell -ExecutionPolicy Bypass -File .\smoke-test.ps1
# Rulati cu profilul local si cu o baza de test. Testul creeaza date sintetice.
# Masina 4 e folosita pentru fluxul de mentenanta (se redeschide la final).

param(
    [string]$BaseUrl = "http://localhost:8081",
    [int]$DelayMs = 1000
)

$script:Pass = 0
$script:Fail = 0
$null = Add-Type -AssemblyName System.Net.Http
$clients = @{
    Student = [System.Net.Http.HttpClient]::new()
    Admin = [System.Net.Http.HttpClient]::new()
    Anonymous = [System.Net.Http.HttpClient]::new()
}

function Call {
    param([string]$Method, [string]$Path, $Body = $null, [string[]]$ExtraHeaders = @(), [string]$As = 'Student')
    $request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::new($Method), "$BaseUrl$Path")
    try {
        if ($Method -eq 'POST' -and $As -ne 'Anonymous') {
            $csrf = Call GET '/auth/csrf' -As $As
            if ($csrf.Code -ne 200) { throw 'Nu s-a putut obtine tokenul CSRF.' }
            $request.Headers.Add('X-CSRF-TOKEN', $csrf.Json.token)
        }
        if ($null -ne $Body) {
            $request.Content = [System.Net.Http.StringContent]::new(
                ($Body | ConvertTo-Json -Compress), [System.Text.Encoding]::UTF8, 'application/json')
        }
        foreach ($header in $ExtraHeaders) {
            $name, $value = $header -split ':\s*', 2
            $request.Headers.Add($name, $value)
        }
        $response = $clients[$As].SendAsync($request).GetAwaiter().GetResult()
        try {
            $text = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            $json = $null
            if ($text) { try { $json = $text | ConvertFrom-Json } catch { } }
            return [pscustomobject]@{ Code = [int]$response.StatusCode; Text = $text; Json = $json }
        } finally { $response.Dispose() }
    } finally { $request.Dispose() }
}

function Check {
    param([string]$Name, [int]$Expected, $Res)
    if ($Res.Code -eq $Expected) {
        Write-Host ("[PASS] {0} -> {1}" -f $Name, $Res.Code) -ForegroundColor Green
        $script:Pass++
    } else {
        Write-Host ("[FAIL] {0} -> asteptat {1}, primit {2}" -f $Name, $Expected, $Res.Code) -ForegroundColor Red
        if ($Res.Text) { Write-Host ("       " + $Res.Text) -ForegroundColor DarkGray }
        $script:Fail++
    }
    Start-Sleep -Milliseconds $DelayMs
}

function Iso([datetime]$d) { return $d.ToString("yyyy-MM-ddTHH:mm:ssZ") }

# zi viitoare aleatoare, ca rularile repetate sa nu se ciocneasca intre ele
$base = (Get-Date).ToUniversalTime().Date.AddDays((Get-Random -Minimum 30 -Maximum 3000)).AddHours(18)
function Slot([int]$fromMin, [int]$toMin) {
    return @{ startTime = (Iso $base.AddMinutes($fromMin)); endTime = (Iso $base.AddMinutes($toMin)) }
}
function BookingBody([int]$user, [int]$machine, [int]$fromMin, [int]$toMin) {
    $s = Slot $fromMin $toMin
    return @{ userId = $user; machineId = $machine; startTime = $s.startTime; endTime = $s.endTime }
}

Write-Host "=== Accounts ===" -ForegroundColor Cyan
Check "anonymous booking access" 401 (Call GET '/bookings' -As Anonymous)
$email = "smoke-$([guid]::NewGuid().ToString('N'))@example.test"
$password = [guid]::NewGuid().ToString('N')
$account = @{ firstName = 'Smoke'; lastName = 'Test'; email = $email; password = $password; passwordConfirmation = $password }
Check "student registration" 201 (Call POST '/auth/register' $account)
Check "duplicate registration" 409 (Call POST '/auth/register' $account)
$student = Call POST '/auth/login' @{ identifier = $email; password = $password }
$admin = Call POST '/auth/login' @{ identifier = 'admin'; password = 'admin' } -As Admin
Check "student login" 200 $student
Check "local administrator login" 200 $admin
if ($student.Code -ne 200 -or $admin.Code -ne 200) { exit 1 }
$studentId = $student.Json.id

Write-Host "=== Machines ===" -ForegroundColor Cyan
Check "GET /machines" 200 (Call GET "/machines")

Write-Host "=== Bookings ===" -ForegroundColor Cyan
$b1 = Call POST "/bookings" (BookingBody $studentId 1 0 90)
Check "create booking m1 18:00-19:30" 201 $b1
Check "acelasi interval, aceeasi masina (suprapunere)" 409 (Call POST "/bookings" (BookingBody $studentId 1 0 90))
Check "acelasi interval, alta masina" 201 (Call POST "/bookings" (BookingBody $studentId 2 0 90))
Check "18:30-19:00 pe m1 (suprapunere partiala)" 409 (Call POST "/bookings" (BookingBody $studentId 1 30 60))
Check "19:30-20:30 pe m1 (slot adiacent)" 201 (Call POST "/bookings" (BookingBody $studentId 1 90 150))
Check "rezervare pentru alt cont" 403 (Call POST "/bookings" (BookingBody 999 1 300 360))
Check "masina inexistenta" 404 (Call POST "/bookings" (BookingBody $studentId 999 300 360))
Check "endTime inaintea startTime" 400 (Call POST "/bookings" (BookingBody $studentId 1 360 300))
Check "startTime in trecut" 400 (Call POST "/bookings" @{ userId = $studentId; machineId = 3; startTime = "2020-01-01T10:00:00Z"; endTime = "2020-01-01T11:00:00Z" })
Check "camp lipsa (machineId)" 400 (Call POST "/bookings" @{ userId = $studentId; startTime = (Iso $base); endTime = (Iso $base.AddMinutes(60)) })
if ($b1.Json) {
    $id = $b1.Json.id
    Check "GET /bookings/{id}" 200 (Call GET "/bookings/$id")
    Check "start inainte de slot" 409 (Call POST "/bookings/$id/start")
    Check "cancel booking" 200 (Call POST "/bookings/$id/cancel")
    Check "cancel a doua oara" 409 (Call POST "/bookings/$id/cancel")
    Check "slot eliberat dupa cancel" 201 (Call POST "/bookings" (BookingBody $studentId 1 0 90))
}
Check "GET /bookings/999999" 404 (Call GET "/bookings/999999")
Check "GET rezervari proprii" 200 (Call GET "/bookings?userId=$studentId")
Check "GET /machines/1/bookings" 200 (Call GET "/machines/1/bookings" -As Admin)
Check "GET /machines/999/bookings" 404 (Call GET "/machines/999/bookings" -As Admin)

Write-Host "=== Faults ===" -ForegroundColor Cyan
Check "report fault" 201 (Call POST "/faults" @{ machineId = 1; reportedBy = $studentId; description = "Water does not drain" })
Check "fault: masina inexistenta" 404 (Call POST "/faults" @{ machineId = 999; reportedBy = $studentId; description = "x" })
Check "fault: alt cont" 403 (Call POST "/faults" @{ machineId = 1; reportedBy = 999; description = "x" })
Check "fault: descriere goala" 400 (Call POST "/faults" @{ machineId = 1; reportedBy = $studentId; description = "   " })
Check "fault: descriere > 500 caractere" 400 (Call POST "/faults" @{ machineId = 1; reportedBy = $studentId; description = ("a" * 501) })
Check "GET /faults?machineId=1" 200 (Call GET "/faults?machineId=1" -As Admin)
Check "GET /faults?machineId=999" 404 (Call GET "/faults?machineId=999" -As Admin)

Write-Host "=== Feedback ===" -ForegroundColor Cyan
Check "submit feedback" 201 (Call POST "/feedback" @{ userId = $studentId; message = "Dryer 01 takes too long" })
Check "feedback fara mesaj" 400 (Call POST "/feedback" @{ userId = $studentId })
Check "feedback: alt cont" 403 (Call POST "/feedback" @{ userId = 999; message = "x" })
Check "GET /feedback" 200 (Call GET "/feedback" -As Admin)

Write-Host "=== Proposals ===" -ForegroundColor Cyan
Check "GET /proposals?status=foo" 400 (Call GET "/proposals?status=foo" -As Admin)
Check "GET /proposals?status=PENDING" 200 (Call GET "/proposals?status=PENDING" -As Admin)
Check "MAINTENANCE fara severity" 400 (Call POST "/proposals" @{ kind = "MAINTENANCE"; targetId = 4; reason = "test" } -As Admin)
Check "MAINTENANCE tinta inexistenta" 404 (Call POST "/proposals" @{ kind = "MAINTENANCE"; targetId = 999; reason = "test"; severity = "HIGH" } -As Admin)

$pen = Call POST "/proposals" @{ kind = "PENALTY"; targetId = $studentId; reason = "3 no-shows"} -As Admin
Check "PENALTY fara severity (default MEDIUM)" 201 $pen
if ($pen.Json) {
    if ($pen.Json.severity -eq "MEDIUM") { Write-Host "       severity = MEDIUM" -ForegroundColor DarkGray }
    $pid1 = $pen.Json.id
    Check "PENALTY duplicat PENDING" 409 (Call POST "/proposals" @{ kind = "PENALTY"; targetId = $studentId; reason = "again" } -As Admin)
    Check "reject de catre student" 403 (Call POST "/proposals/$pid1/reject" @{ decidedBy = 2 })
    Check "reject de catre admin" 200 (Call POST "/proposals/$pid1/reject" @{ decidedBy = 1 } -As Admin)
    Check "reject a doua oara" 409 (Call POST "/proposals/$pid1/reject" @{ decidedBy = 1 } -As Admin)
}

$mnt = Call POST "/proposals" @{ kind = "MAINTENANCE"; targetId = 4; reason = "4 faults in 24h"; severity = "HIGH" } -As Admin
Check "MAINTENANCE m4" 201 $mnt
if ($mnt.Json) {
    $pid2 = $mnt.Json.id
    Check "MAINTENANCE duplicat PENDING" 409 (Call POST "/proposals" @{ kind = "MAINTENANCE"; targetId = 4; reason = "again"; severity = "LOW" } -As Admin)
    Check "approve de catre student" 403 (Call POST "/proposals/$pid2/approve" @{ decidedBy = 2 })
    Check "approve de catre admin" 200 (Call POST "/proposals/$pid2/approve" @{ decidedBy = 1 } -As Admin)
    Check "approve a doua oara" 409 (Call POST "/proposals/$pid2/approve" @{ decidedBy = 1 } -As Admin)
    Check "rezervare pe masina in mentenanta" 409 (Call POST "/bookings" (BookingBody $studentId 4 0 60))
    Check "close maintenance" 200 (Call POST "/machines/4/maintenance/close" -As Admin)
    Check "close maintenance a doua oara" 409 (Call POST "/machines/4/maintenance/close" -As Admin)
}

Write-Host "=== CORS ===" -ForegroundColor Cyan
Check "preflight de pe localhost:5173" 200 (Call OPTIONS "/machines" $null @("Origin: http://localhost:5173", "Access-Control-Request-Method: GET"))
Check "preflight de pe origin necunoscut" 403 (Call OPTIONS "/machines" $null @("Origin: http://evil.example", "Access-Control-Request-Method: GET"))

Check "student logout" 204 (Call POST '/auth/logout')
Check "student session closed" 401 (Call GET '/auth/session')
Check "administrator logout" 204 (Call POST '/auth/logout' -As Admin)
Check "administrator session closed" 401 (Call GET '/auth/session' -As Admin)
$clients.Values | ForEach-Object { $_.Dispose() }

Write-Host ""
$color = if ($script:Fail -eq 0) { "Green" } else { "Red" }
Write-Host ("Rezultat: {0} PASS, {1} FAIL" -f $script:Pass, $script:Fail) -ForegroundColor $color
exit $script:Fail
