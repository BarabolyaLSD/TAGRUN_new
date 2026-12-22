package ua.lovanky.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import ua.lovanky.app.ble.BleGameService
import ua.lovanky.app.core.Snapshot
import ua.lovanky.app.core.Status
import ua.lovanky.app.core.TransferCheck
import ua.lovanky.app.game.GameBus
import ua.lovanky.app.game.GameRepository
import java.util.Locale

private enum class GameScreen { HOME, SESSION, PLAYERS, PROFILE, SETTINGS }

private fun tr(key: String, language: String): String {
    val translations = mapOf(
        "Старт" to listOf("Home", "Start"),
        "Сесія" to listOf("Session", "Sesja"),
        "Гравці" to listOf("Players", "Gracze"),
        "Аватар" to listOf("Avatar", "Awatar"),
        "Опції" to listOf("Settings", "Opcje"),
        "ГРА ПОЧИНАЄТЬСЯ ПОРУЧ" to listOf("THE GAME STARTS NEARBY", "GRA ZACZYNA SIĘ W POBLIŻU"),
        "Офлайн-гра поруч із друзями. Інтернет не потрібен." to listOf("Offline game with friends nearby. No internet required.", "Gra offline ze znajomymi w pobliżu. Internet nie jest potrzebny."),
        "ПОЛЮВАННЯ ПОЧИНАЄТЬСЯ" to listOf("THE CHASE BEGINS", "POŚCIG SIĘ ZACZYNA"),
        "Створи сесію або приєднайся до друзів поблизу." to listOf("Create a session or join nearby friends.", "Utwórz sesję lub dołącz do znajomych w pobliżu."),
        "ТВІЙ ПРОФІЛЬ" to listOf("YOUR PROFILE", "TWÓJ PROFIL"),
        "Ім’я гравця" to listOf("Player name", "Nazwa gracza"),
        "Увімкни Bluetooth і повтори спробу." to listOf("Turn on Bluetooth and try again.", "Włącz Bluetooth i spróbuj ponownie."),
        "＋  СТВОРИТИ СЕСІЮ" to listOf("＋  CREATE SESSION", "＋  UTWÓRZ SESJĘ"),
        "ПРИЄДНАТИСЯ ДО СЕСІЇ" to listOf("JOIN A SESSION", "DOŁĄCZ DO SESJI"),
        "Код із 6 символів" to listOf("6-character code", "Kod 6-znakowy"),
        "ПРИЄДНАТИСЯ" to listOf("JOIN", "DOŁĄCZ"),
        "СКАНУВАТИ QR" to listOf("SCAN QR", "SKANUJ QR"),
        "QR зчитано. Натисни «Приєднатися»." to listOf("QR scanned. Tap Join.", "Zeskanowano QR. Kliknij Dołącz."),
        "Некоректний QR-код ЛОВАНОК." to listOf("Invalid TAGRUN QR code.", "Nieprawidłowy kod QR TAGRUN."),
        "Помилка сканування QR" to listOf("QR scanning error", "Błąd skanowania QR"),
        "Потрібні дозволи Bluetooth і сповіщень." to listOf("Bluetooth and notification permissions are required.", "Wymagane są uprawnienia Bluetooth i powiadomień."),
        "СЕСІЯ АКТИВНА" to listOf("SESSION ACTIVE", "SESJA AKTYWNA"),
        "КОД СЕСІЇ" to listOf("SESSION CODE", "KOD SESJI"),
        "СХОВАТИ QR" to listOf("HIDE QR", "UKRYJ QR"),
        "ПОКАЗАТИ QR ДЛЯ ПРИЄДНАННЯ" to listOf("SHOW JOIN QR", "POKAŻ KOD QR"),
        "QR-код сесії" to listOf("Session QR code", "Kod QR sesji"),
        "●  ТИ ЛОВЕЦЬ" to listOf("●  YOU ARE IT", "●  TY GONISZ"),
        "●  ТИ НЕ ЛОВЕЦЬ" to listOf("●  YOU ARE SAFE", "●  NIE GONISZ"),
        "Знайди наступного гравця та передай мітку." to listOf("Find another player and pass the tag.", "Znajdź kolejnego gracza i przekaż znacznik."),
        "Ти в безпеці. Але будь напоготові." to listOf("You are safe. Stay alert.", "Jesteś bezpieczny. Zachowaj czujność."),
        "ЗАХИСТ ВІД ПОВЕРНЕННЯ: " to listOf("TAG RETURN COOLDOWN: ", "BLOKADA ZWROTU ZNACZNIKA: "),
        "ГРАВЦІ" to listOf("PLAYERS", "GRACZE"),
        "ЗВ’ЯЗОК" to listOf("CONNECTION", "POŁĄCZENIE"),
        "ПЕРЕГЛЯНУТИ ГРАВЦІВ" to listOf("VIEW PLAYERS", "ZOBACZ GRACZY"),
        "УЧАСНИКИ СЕСІЇ" to listOf("SESSION PLAYERS", "GRACZE W SESJI"),
        "Кількість телефонів, виявлених через Bluetooth." to listOf("Number of phones detected via Bluetooth.", "Liczba telefonów wykrytych przez Bluetooth."),
        "ГРАВЦІ У СЕСІЇ" to listOf("PLAYERS IN SESSION", "GRACZE W SESJI"),
        "Ти" to listOf("You", "Ty"),
        "ЦЕ ТИ" to listOf("YOU", "TY"),
        "ПОРУЧ" to listOf("NEARBY", "W POBLIŻU"),
        "ОБЕРИ, КОМУ ПЕРЕДАТИ МІТКУ" to listOf("CHOOSE WHO GETS THE TAG", "WYBIERZ, KOMU PRZEKAZAĆ ZNACZNIK"),
        "Передати мітку" to listOf("Pass the tag", "Przekaż znacznik"),
        "ЗАХИСТ" to listOf("COOLDOWN", "BLOKADA"),
        "Очікуємо на інших гравців. Переконайся, що в них відкрита ця сама сесія." to listOf("Waiting for other players. Make sure they have the same session open.", "Oczekiwanie na innych graczy. Upewnij się, że mają otwartą tę samą sesję."),
        "НАЗАД ДО СЕСІЇ" to listOf("BACK TO SESSION", "WRÓĆ DO SESJI"),
        "ТВІЙ ПЕРСОНАЖ" to listOf("YOUR CHARACTER", "TWOJA POSTAĆ"),
        "Обери аватар і введи ім’я, яке побачать інші." to listOf("Choose an avatar and enter the name others will see.", "Wybierz awatar i wpisz nazwę widoczną dla innych."),
        "ОБЕРИ АВАТАР" to listOf("CHOOSE AVATAR", "WYBIERZ AWATARA"),
        "Профіль збережено." to listOf("Profile saved.", "Profil zapisany."),
        "ЗБЕРЕГТИ ПРОФІЛЬ" to listOf("SAVE PROFILE", "ZAPISZ PROFIL"),
        "Вибір зберігається на телефоні й доступний офлайн." to listOf("Your choice is saved on this phone and available offline.", "Wybór jest zapisywany w telefonie i dostępny offline."),
        "НАЛАШТУВАННЯ" to listOf("SETTINGS", "USTAWIENIA"),
        "Параметри поточної гри." to listOf("Current game settings.", "Ustawienia bieżącej gry."),
        "Режим" to listOf("Mode", "Tryb"),
        "Повністю офлайн" to listOf("Fully offline", "Całkowicie offline"),
        "Передача мітки" to listOf("Tag transfer", "Przekazanie znacznika"),
        "Автоматично через Bluetooth" to listOf("Automatically via Bluetooth", "Automatycznie przez Bluetooth"),
        "Захист від повернення" to listOf("Tag return cooldown", "Blokada zwrotu znacznika"),
        "5 хвилин" to listOf("5 minutes", "5 minut"),
        "Сповіщення" to listOf("Notifications", "Powiadomienia"),
        "З вібровідгуком" to listOf("With vibration", "Z wibracją"),
        "ЗАВЕРШИТИ СЕСІЮ" to listOf("END SESSION", "ZAKOŃCZ SESJĘ"),
        "Ти завершив сесію." to listOf("You ended the session.", "Zakończono sesję."),
        "Bluetooth працює у фоні, поки активна сесія." to listOf("Bluetooth runs in the background while the session is active.", "Bluetooth działa w tle, gdy sesja jest aktywna."),
        "Спочатку створи або приєднайся до сесії." to listOf("Create or join a session first.", "Najpierw utwórz sesję lub do niej dołącz."),
        "Сесію створено. Запроси друзів за кодом або QR." to listOf("Session created. Invite friends with the code or QR.", "Sesja utworzona. Zaproś znajomych za pomocą kodu lub QR."),
        "Шукаємо гравців цієї сесії через Bluetooth." to listOf("Looking for players in this session via Bluetooth.", "Wyszukiwanie graczy tej sesji przez Bluetooth."),
        "ОТРИМАНІ МІТКИ" to listOf("TAGS RECEIVED", "OTRZYMANE ZNACZNIKI"),
        "Передачу запущено. Очікуємо підтвердження." to listOf("Transfer started. Waiting for confirmation.", "Przekazanie rozpoczęte. Czekamy na potwierdzenie."),
        "Гравця не видно поруч. Передача неможлива." to listOf("Player is not in range. Transfer is not possible.", "Gracza nie widać w pobliżu. Przekazanie niemożliwe."),
        "Гравець ще підключається. Спробуй за мить." to listOf("Player is still connecting. Try again in a moment.", "Gracz jeszcze się łączy. Spróbuj za chwilę."),
        "Захист від повернення: цьому гравцю мітку поки не можна передати." to listOf("Return cooldown: you can't pass the tag to this player yet.", "Blokada zwrotu: nie możesz jeszcze przekazać znacznika temu graczowi."),
        "Інша передача ще триває." to listOf("Another transfer is still in progress.", "Inne przekazanie jeszcze trwa."),
        "Ти зараз не ловець." to listOf("You are not it right now.", "Teraz nie gonisz."),
        "Передачу скасовано: гравець зник із радіуса." to listOf("Transfer cancelled: the player went out of range.", "Przekazanie anulowane: gracz wyszedł poza zasięg."),
        "Передачу скасовано: немає відповіді." to listOf("Transfer cancelled: no response.", "Przekazanie anulowane: brak odpowiedzi."),
        "Гравець відхилив передачу." to listOf("The player declined the transfer.", "Gracz odrzucił przekazanie."),
        "Очікуємо підтвердження одержувача…" to listOf("Waiting for the receiver to confirm…", "Czekamy na potwierdzenie odbiorcy…"),
        "Автопередача мітки поруч" to listOf("Auto-pass tag to a nearby player", "Automatyczne przekazanie znacznika"),
        "МОВА" to listOf("LANGUAGE", "JĘZYK")
    )
    val values = translations[key] ?: return key
    return when (language) { "en" -> values[0]; "pl" -> values[1]; else -> key }
}

class MainActivity : ComponentActivity() {
    private var snapshot by mutableStateOf<Snapshot?>(null)
    private var eventCounter = 0
    private var lastEvent by mutableStateOf<Pair<Int, GameBus.Event>?>(null)
    private val busListener = object : GameBus.Listener {
        override fun onSnapshot(snapshot: Snapshot) { this@MainActivity.snapshot = snapshot }
        override fun onEvent(event: GameBus.Event) { lastEvent = Pair(eventCounter++, event) }
    }
    private var hasBlePermissions by mutableStateOf(false)
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasBlePermissions = bluetoothPermissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    }
    private val enableBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNeededPermissions()
        setContent {
            val forest = Color(0xFF10251F)
            val panel = Color(0xFF1B382F)
            val mint = Color(0xFF9BE3B0)
            val amber = Color(0xFFFFB45C)
            MaterialTheme(colorScheme = darkColorScheme(primary = mint, secondary = amber, background = forest, surface = panel, onSurface = Color.White, onBackground = Color.White)) {
                var language by remember { mutableStateOf(GameRepository.language(this)) }
                var nickname by remember { mutableStateOf(GameRepository.currentName(this)) }
                var avatar by remember { mutableStateOf(GameRepository.currentAvatar(this)) }
                var gameCode by remember { mutableStateOf(GameRepository.currentCode(this)) }
                var activeCode by remember { mutableStateOf(GameRepository.currentCode(this@MainActivity)) }
                var showQr by remember { mutableStateOf(false) }
                var status by remember { mutableStateOf(tr("Офлайн-гра поруч із друзями. Інтернет не потрібен.", language)) }
                LaunchedEffect(language) {
                    val statusKeys = listOf(
                        "Офлайн-гра поруч із друзями. Інтернет не потрібен.",
                        "Спочатку створи або приєднайся до сесії.",
                        "Увімкни Bluetooth і повтори спробу.",
                        "Сесію створено. Запроси друзів за кодом або QR.",
                        "Шукаємо гравців цієї сесії через Bluetooth.",
                        "QR зчитано. Натисни «Приєднатися».",
                        "Некоректний QR-код ЛОВАНОК.",
                        "Помилка сканування QR",
                        "Профіль збережено.",
                        "Ти завершив сесію."
                    )
                    val matchingKey = statusKeys.firstOrNull { key ->
                        status in listOf(key, tr(key, "en"), tr(key, "pl"))
                    }
                    if (matchingKey != null) status = tr(matchingKey, language)
                }
                var screen by remember { mutableStateOf(if (activeCode.isBlank()) GameScreen.HOME else GameScreen.SESSION) }
                // Єдине джерело правди — знімок від сервісу (core.GameEngine); до його появи беремо збережений стан.
                val snap = snapshot
                val tagHolder = snap?.isHolder ?: GameRepository.isTagHolder(this@MainActivity)
                val playerCount = snap?.playerCount ?: 1
                val receivedTags = snap?.receivedCount ?: GameRepository.receivedTagCount(this@MainActivity)
                val cooldown = snap?.cooldownMsLeft ?: 0L
                val peers = snap?.peers ?: emptyList()
                val autoEnabled = snap?.autoEnabled ?: GameRepository.loadPersisted(this@MainActivity).autoEnabled
                val event = lastEvent
                LaunchedEffect(event) { event?.let { status = eventText(it.second, language) } }
                Scaffold(containerColor = forest, bottomBar = {
                    NavigationBar(containerColor = Color(0xFF0B1C17)) {
                        listOf(Triple(GameScreen.HOME, tr("Старт", language), "⌂"), Triple(GameScreen.SESSION, tr("Сесія", language), "●"),
                            Triple(GameScreen.PLAYERS, tr("Гравці", language), "♟"), Triple(GameScreen.PROFILE, tr("Аватар", language), "☺"),
                            Triple(GameScreen.SETTINGS, tr("Опції", language), "⚙")).forEach { (target, label, glyph) ->
                            NavigationBarItem(selected = screen == target, onClick = {
                                if ((target == GameScreen.SESSION || target == GameScreen.PLAYERS) && activeCode.isBlank()) {
                                    status = tr("Спочатку створи або приєднайся до сесії.", language); screen = GameScreen.HOME
                                } else screen = target
                            }, icon = { Text(glyph, fontSize = 20.sp) }, label = { Text(label, fontSize = 10.sp) })
                        }
                    }
                }) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).imePadding().padding(horizontal = 14.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Image(painter = painterResource(R.drawable.the_mark_icon), contentDescription = "TAGRUN",
                                modifier = Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("TAGRUN", fontSize = 28.sp, fontWeight = FontWeight.Black, color = mint, letterSpacing = 3.sp)
                                Text(tr("ГРА ПОЧИНАЄТЬСЯ ПОРУЧ", language), fontSize = 10.sp, color = amber, letterSpacing = 2.sp)
                            }
                            Surface(shape = CircleShape, color = panel) { Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Text(avatar, fontSize = 28.sp) } }
                        }
                        Spacer(Modifier.height(16.dp))
                        AnimatedContent(modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()), targetState = screen, transitionSpec = {
                            (fadeIn() + slideInHorizontally { it / 5 }).togetherWith(fadeOut() + slideOutHorizontally { -it / 5 })
                        }, label = "game-screens") { page ->
                            when (page) {
                                GameScreen.HOME -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                                    Hero(tr("ПОЛЮВАННЯ ПОЧИНАЄТЬСЯ", language), tr("Створи сесію або приєднайся до друзів поблизу.", language), amber)
                                    Text(tr("ТВІЙ ПРОФІЛЬ", language), color = mint, fontWeight = FontWeight.Bold)
                                    OutlinedTextField(nickname, { nickname = it.take(20) }, label = { Text(tr("Ім’я гравця", language)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                    Button(enabled = activeCode.isBlank() && nickname.isNotBlank() && hasBlePermissions, onClick = {
                                        if (!ensureBluetoothEnabled()) { status = tr("Увімкни Bluetooth і повтори спробу.", language); return@Button }
                                        GameRepository.saveProfile(this@MainActivity, nickname, avatar)
                                        activeCode = GameRepository.createGame(this@MainActivity, nickname)
                                        gameCode = activeCode; snapshot = null; GameBus.reset()
                                        startBle(activeCode, nickname); status = tr("Сесію створено. Запроси друзів за кодом або QR.", language)
                                        screen = GameScreen.SESSION
                                    }, modifier = Modifier.fillMaxWidth().height(54.dp), colors = ButtonDefaults.buttonColors(containerColor = amber, contentColor = Color(0xFF2C1700))) {
                                        Text(tr("＋  СТВОРИТИ СЕСІЮ", language), fontWeight = FontWeight.ExtraBold)
                                    }
                                    Divider(color = Color(0xFF3B5B4E))
                                    Text(tr("ПРИЄДНАТИСЯ ДО СЕСІЇ", language), color = mint, fontWeight = FontWeight.Bold)
                                    OutlinedTextField(gameCode, { gameCode = it.uppercase(Locale.ROOT).filter(Char::isLetterOrDigit).take(6) },
                                        label = { Text(tr("Код із 6 символів", language)) }, enabled = activeCode.isBlank(), singleLine = true, modifier = Modifier.fillMaxWidth())
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(enabled = activeCode.isBlank() && nickname.isNotBlank() && gameCode.length == 6 && hasBlePermissions, onClick = {
                                            if (!ensureBluetoothEnabled()) { status = tr("Увімкни Bluetooth і повтори спробу.", language); return@Button }
                                            GameRepository.saveProfile(this@MainActivity, nickname, avatar)
                                            activeCode = GameRepository.joinGame(this@MainActivity, gameCode, nickname)
                                            snapshot = null; GameBus.reset()
                                            startBle(activeCode, nickname); status = tr("Шукаємо гравців цієї сесії через Bluetooth.", language)
                                            screen = GameScreen.SESSION
                                        }, modifier = Modifier.weight(1f).height(50.dp)) { Text(tr("ПРИЄДНАТИСЯ", language)) }
                                        OutlinedButton(enabled = activeCode.isBlank(), onClick = {
                                            GmsBarcodeScanning.getClient(this@MainActivity).startScan()
                                                .addOnSuccessListener { barcode ->
                                                    val raw = barcode.rawValue.orEmpty().trim().uppercase(Locale.ROOT)
                                                    val codePattern = Regex("[A-HJ-NP-Z2-9]{6}")
                                                    // QR може містити назву TAGRUN, URL або пробіли — беремо останній код.
                                                    val parsed = codePattern.findAll(raw).lastOrNull()?.value.orEmpty()
                                                    if (parsed.isNotBlank()) {
                                                        gameCode = parsed
                                                        status = tr("QR зчитано. Натисни «Приєднатися».", language)
                                                    } else status = tr("Некоректний QR-код ЛОВАНОК.", language)
                                                }.addOnFailureListener { status = tr("Помилка сканування QR", language) }
                                        }, modifier = Modifier.weight(1f).height(50.dp)) { Text(tr("СКАНУВАТИ QR", language)) }
                                    }
                                    if (!hasBlePermissions) Text(tr("Потрібні дозволи Bluetooth і сповіщень.", language), color = amber)
                                    Text(status, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                }
                                GameScreen.SESSION -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(13.dp)) {
                                    Hero(tr("СЕСІЯ АКТИВНА", language), status, mint)
                                    Text(tr("КОД СЕСІЇ", language), color = amber, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                                    Text(activeCode, fontSize = 34.sp, fontWeight = FontWeight.Black, letterSpacing = 7.sp)
                                    OutlinedButton(onClick = { showQr = !showQr }) { Text(if (showQr) tr("СХОВАТИ QR", language) else tr("ПОКАЗАТИ QR ДЛЯ ПРИЄДНАННЯ", language)) }
                                    if (showQr) Image(makeQr("TAGRUN:$activeCode").asImageBitmap(), tr("QR-код сесії", language), Modifier.size(185.dp).clip(RoundedCornerShape(16.dp)))
                                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp),
                                        colors = CardDefaults.cardColors(containerColor = if (tagHolder) Color(0xFF5A2026) else Color(0xFF174A36))) {
                                        Column(Modifier.fillMaxWidth().padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(if (tagHolder) tr("●  ТИ ЛОВЕЦЬ", language) else tr("●  ТИ НЕ ЛОВЕЦЬ", language), fontSize = 25.sp, fontWeight = FontWeight.Black,
                                                color = if (tagHolder) Color(0xFFFF8A8A) else mint)
                                            Text(if (tagHolder) tr("Знайди наступного гравця та передай мітку.", language) else tr("Ти в безпеці. Але будь напоготові.", language),
                                                color = Color.White, textAlign = TextAlign.Center)
                                        }
                                    }
                                    if (cooldown > 0) Text(tr("ЗАХИСТ ВІД ПОВЕРНЕННЯ: ", language) + timeText(cooldown) + (snap?.cooldownPeerName?.let { " • $it" } ?: ""), color = amber, fontWeight = FontWeight.Bold)
                                    if (snap?.awaitingConfirm == true) Text(tr("Очікуємо підтвердження одержувача…", language), color = amber)
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Stat(tr("ГРАВЦІ", language), playerCount.toString(), Modifier.weight(1f))
                                        Stat(tr("ЗВ’ЯЗОК", language), "Bluetooth", Modifier.weight(1f))
                                        Stat(tr("ОТРИМАНІ МІТКИ", language), receivedTags.toString(), Modifier.weight(1f))
                                    }
                                    Button(onClick = { screen = GameScreen.PLAYERS }, modifier = Modifier.fillMaxWidth()) { Text(tr("ПЕРЕГЛЯНУТИ ГРАВЦІВ", language)) }
                                }
                                GameScreen.PLAYERS -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Hero(tr("УЧАСНИКИ СЕСІЇ", language), tr("Кількість телефонів, виявлених через Bluetooth.", language), amber)
                                    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = panel)) {
                                        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(playerCount.toString(), fontSize = 54.sp, fontWeight = FontWeight.Black, color = mint)
                                            Text(tr("ГРАВЦІ У СЕСІЇ", language), color = Color.LightGray, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Player(avatar, if (nickname.isBlank()) tr("Ти", language) else nickname, tr("ЦЕ ТИ", language), tagHolder)
                                    peers.forEach { Player("🎮", it.name ?: "…", tr("ПОРУЧ", language), it.isOwner) }
                                    if (tagHolder) {
                                        Text(tr("ОБЕРИ, КОМУ ПЕРЕДАТИ МІТКУ", language), color = amber, fontWeight = FontWeight.Bold)
                                        peers.forEach { peer ->
                                            OutlinedButton(enabled = peer.canTransfer, onClick = {
                                                startService(Intent(this@MainActivity, BleGameService::class.java).apply {
                                                    action = BleGameService.ACTION_TRANSFER
                                                    putExtra(BleGameService.EXTRA_TARGET_ID, peer.id)
                                                })
                                            }, modifier = Modifier.fillMaxWidth()) {
                                                Text(when {
                                                    peer.blockedMsLeft > 0 -> "${peer.name ?: "…"} • ${tr("ЗАХИСТ", language)} ${timeText(peer.blockedMsLeft)}"
                                                    peer.name == null -> "…"
                                                    else -> "${tr("Передати мітку", language)}: ${peer.name}"
                                                })
                                            }
                                        }
                                    }
                                    if (peers.isEmpty()) Text(tr("Очікуємо на інших гравців. Переконайся, що в них відкрита ця сама сесія.", language), color = Color.LightGray)
                                    OutlinedButton(onClick = { screen = GameScreen.SESSION }, modifier = Modifier.fillMaxWidth()) { Text(tr("НАЗАД ДО СЕСІЇ", language)) }
                                }
                                GameScreen.PROFILE -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                                    Hero(tr("ТВІЙ ПЕРСОНАЖ", language), tr("Обери аватар і введи ім’я, яке побачать інші.", language), mint)
                                    OutlinedTextField(nickname, { nickname = it.take(20) }, label = { Text(tr("Ім’я гравця", language)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                    Text(tr("ОБЕРИ АВАТАР", language), color = amber, fontWeight = FontWeight.Bold)
                                    listOf("🐺", "🦊", "🐻", "🐱", "🐸", "🦝", "🐯", "🐼", "🦁", "🐵", "🤖", "👾").chunked(4).forEach { group ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                            group.forEach { choice ->
                                                Surface(onClick = { avatar = choice }, shape = RoundedCornerShape(16.dp),
                                                    color = if (avatar == choice) Color(0xFF426B55) else panel,
                                                    border = if (avatar == choice) androidx.compose.foundation.BorderStroke(2.dp, mint) else null) {
                                                    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) { Text(choice, fontSize = 31.sp) }
                                                }
                                            }
                                        }
                                    }
                                    Button(onClick = {
                                        GameRepository.saveProfile(this@MainActivity, nickname, avatar)
                                        if (activeCode.isNotBlank()) startService(Intent(this@MainActivity, BleGameService::class.java).apply {
                                            action = BleGameService.ACTION_PROFILE; putExtra(BleGameService.EXTRA_NAME, nickname)
                                        })
                                        status = tr("Профіль збережено.", language)
                                        screen = if (activeCode.isBlank()) GameScreen.HOME else GameScreen.SESSION
                                    }, modifier = Modifier.fillMaxWidth()) { Text(tr("ЗБЕРЕГТИ ПРОФІЛЬ", language)) }
                                    Text(tr("Вибір зберігається на телефоні й доступний офлайн.", language), color = Color.LightGray)
                                }
                                GameScreen.SETTINGS -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Hero(tr("НАЛАШТУВАННЯ", language), tr("Параметри поточної гри.", language), amber)
                                    Text(tr("МОВА", language), color = Color(0xFF9BE3B0), fontWeight = FontWeight.Bold)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        listOf("uk" to "Українська", "en" to "English", "pl" to "Polski").forEach { (code, label) ->
                                            if (language == code) Button(onClick = { language = code; GameRepository.saveLanguage(this@MainActivity, code) }, modifier = Modifier.weight(1f)) { Text(label) }
                                            else OutlinedButton(onClick = { language = code; GameRepository.saveLanguage(this@MainActivity, code) }, modifier = Modifier.weight(1f)) { Text(label) }
                                        }
                                    }
                                    Setting(tr("Режим", language), tr("Повністю офлайн", language))
                                    if (activeCode.isNotBlank()) Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF1B382F)), shape = RoundedCornerShape(14.dp)) {
                                        Row(Modifier.fillMaxWidth().padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Text(tr("Автопередача мітки поруч", language), Modifier.weight(1f))
                                            Switch(checked = autoEnabled, onCheckedChange = { on ->
                                                startService(Intent(this@MainActivity, BleGameService::class.java).apply {
                                                    action = BleGameService.ACTION_AUTO; putExtra(BleGameService.EXTRA_ENABLED, on)
                                                })
                                            })
                                        }
                                    }
                                    Setting(tr("Захист від повернення", language), tr("5 хвилин", language))
                                    Setting(tr("Сповіщення", language), tr("З вібровідгуком", language))
                                    if (activeCode.isNotBlank()) OutlinedButton(onClick = {
                                        stopService(Intent(this@MainActivity, BleGameService::class.java))
                                        GameRepository.clear(this@MainActivity); GameBus.reset(); snapshot = null
                                        activeCode = ""; gameCode = ""; showQr = false
                                        status = tr("Ти завершив сесію.", language)
                                        screen = GameScreen.HOME
                                    }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF8A8A))) {
                                        Text(tr("ЗАВЕРШИТИ СЕСІЮ", language))
                                    }
                                    Text(tr("Bluetooth працює у фоні, поки активна сесія.", language), color = Color.LightGray)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable private fun Hero(title: String, subtitle: String, accent: Color) {
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF1B382F))) {
            Column(Modifier.padding(18.dp)) {
                Text(title, color = accent, fontWeight = FontWeight.Black, letterSpacing = 1.3.sp)
                Spacer(Modifier.height(5.dp))
                Text(subtitle, color = Color(0xFFD8E5DC))
            }
        }
    }
    @Composable private fun Stat(label: String, value: String, modifier: Modifier) {
        Card(modifier, colors = CardDefaults.cardColors(containerColor = Color(0xFF1B382F)), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(13.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(value, color = Color(0xFF9BE3B0), fontWeight = FontWeight.Bold)
                Text(label, color = Color.LightGray, fontSize = 10.sp)
            }
        }
    }
    @Composable private fun Player(avatar: String, name: String, detail: String, owner: Boolean = false) {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = if (owner) Color(0xFF5A2026) else Color(0xFF174A36)), shape = RoundedCornerShape(16.dp)) {
            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(avatar, fontSize = 28.sp); Spacer(Modifier.width(14.dp))
                Text(name, Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.Bold)
                Text(detail, color = if (owner) Color(0xFFFF8A8A) else Color(0xFF9BE3B0), fontSize = 10.sp)
            }
        }
    }
    @Composable private fun Setting(title: String, value: String) {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF1B382F)), shape = RoundedCornerShape(14.dp)) {
            Row(Modifier.fillMaxWidth().padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f)); Text(value, color = Color(0xFFFFB45C), fontWeight = FontWeight.Bold)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        GameBus.add(busListener)
        snapshot = GameBus.latest                      // повний знімок одразу — список гравців не «застряє» після фону
        val code = GameRepository.currentCode(this)
        // Сесія активна, а сервіс не працює (наприклад, його зупинила система) — піднімаємо його знову зі збереженого стану.
        if (code.isNotBlank() && !GameBus.serviceRunning && bluetoothPermissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED } &&
            (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter?.isEnabled == true) startBle(code, GameRepository.currentName(this))
    }
    override fun onStop() {
        GameBus.remove(busListener)
        super.onStop()
    }
    private fun ensureBluetoothEnabled(): Boolean {
        val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter?.isEnabled == true) return true
        enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)); return false
    }
    private fun startBle(code: String, name: String) {
        val intent = Intent(this, BleGameService::class.java).apply {
            action = BleGameService.ACTION_START
            putExtra(BleGameService.EXTRA_CODE, code); putExtra(BleGameService.EXTRA_NAME, name)
        }
        ContextCompat.startForegroundService(this, intent)
    }
    private fun makeQr(value: String): Bitmap {
        val matrix = MultiFormatWriter().encode(value, BarcodeFormat.QR_CODE, 600, 600)
        val bitmap = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888)
        for (x in 0 until 600) for (y in 0 until 600) bitmap.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        return bitmap
    }
    private fun eventText(e: GameBus.Event, language: String): String = when (e) {
        is GameBus.Event.Check -> when (e.check) {
            TransferCheck.OK -> tr("Передачу запущено. Очікуємо підтвердження.", language)
            TransferCheck.NOT_VISIBLE -> tr("Гравця не видно поруч. Передача неможлива.", language)
            TransferCheck.NAME_UNKNOWN -> tr("Гравець ще підключається. Спробуй за мить.", language)
            TransferCheck.COOLDOWN -> tr("Захист від повернення: цьому гравцю мітку поки не можна передати.", language)
            TransferCheck.BUSY -> tr("Інша передача ще триває.", language)
            TransferCheck.NOT_HOLDER, TransferCheck.SELF -> tr("Ти зараз не ловець.", language)
        }
        is GameBus.Event.TransferStatus -> when (e.status) {
            Status.TRANSFER_STARTED -> tr("Передачу запущено. Очікуємо підтвердження.", language)
            Status.TRANSFER_CANCELLED_NOT_VISIBLE -> tr("Передачу скасовано: гравець зник із радіуса.", language)
            Status.TRANSFER_TIMEOUT -> tr("Передачу скасовано: немає відповіді.", language)
            Status.TRANSFER_REJECTED -> tr("Гравець відхилив передачу.", language)
        }
        is GameBus.Event.Radio -> e.message
    }
    private fun timeText(ms: Long): String {
        val seconds = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60L, seconds % 60L)
    }
    private fun bluetoothPermissions(): List<String> {
        val result = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            result += Manifest.permission.BLUETOOTH_SCAN; result += Manifest.permission.BLUETOOTH_ADVERTISE; result += Manifest.permission.BLUETOOTH_CONNECT
        } else result += Manifest.permission.ACCESS_FINE_LOCATION
        return result
    }
    private fun requestNeededPermissions() {
        val required = bluetoothPermissions() + if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        val missing = required.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        hasBlePermissions = bluetoothPermissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) permissions.launch(missing.toTypedArray())
    }
}
