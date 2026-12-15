package com.bakoel.reminative

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bakoel.reminative.data.RoomRepository
import com.bakoel.reminative.data.RoomSnapshot
import com.bakoel.reminative.engine.BotTurnExecutor
import com.bakoel.reminative.engine.Card
import com.bakoel.reminative.engine.GameActionEngine
import com.bakoel.reminative.engine.PlayerState
import com.bakoel.reminative.engine.Suit
import com.bakoel.reminative.engine.TurnActionOutcome
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FirebaseApp.initializeApp(this)
        val repository = RoomRepository()
        val localPlayerId = "player_" + UUID.randomUUID().toString().take(8)

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    RemiAppRoot(
                        repository = repository,
                        localPlayerId = localPlayerId
                    )
                }
            }
        }
    }
}

@Composable
fun RemiAppRoot(
    repository: RoomRepository,
    localPlayerId: String
) {
    val scope = rememberCoroutineScope()
    var playerName by remember { mutableStateOf("bakoel") }
    var joinCodeInput by remember { mutableStateOf("") }
    var activeRoomCode by remember { mutableStateOf<String?>(null) }
    var roomState by remember { mutableStateOf<RoomSnapshot?>(null) }
    var statusBanner by remember { mutableStateOf("Siap bermain Remi Native Mabar.") }
    var selectedHandCardIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedDiscardStartIndex by remember { mutableStateOf<Int?>(null) }
    var isExecutingBotTurn by remember { mutableStateOf(false) }

    LaunchedEffect(activeRoomCode) {
        val code = activeRoomCode ?: return@LaunchedEffect
        repository.observeRoom(code).collect { snapshot ->
            roomState = snapshot
        }
    }

    LaunchedEffect(
        roomState?.status,
        roomState?.currentTurnSeat,
        roomState?.roundNumber,
        roomState?.discardPile?.size
    ) {
        val room = roomState ?: return@LaunchedEffect
        val code = activeRoomCode ?: return@LaunchedEffect
        if (room.status != "PLAYING") return@LaunchedEffect
        if (room.hostId != localPlayerId) return@LaunchedEffect
        if (isExecutingBotTurn) return@LaunchedEffect

        val activePlayer = room.players.firstOrNull { it.seatIndex == room.currentTurnSeat }
        if (activePlayer == null || !BotTurnExecutor.isBotPlayer(activePlayer)) return@LaunchedEffect
        val botPlayer = activePlayer

        val joker = room.jokerTemplate ?: return@LaunchedEffect
        isExecutingBotTurn = true
        try {
            delay(750L)
            val turnRes = BotTurnExecutor.executeSimpleTurn(
                players = room.players,
                botPlayerId = botPlayer.id,
                drawPile = room.drawPile,
                discardPile = room.discardPile,
                currentTurnSeat = room.currentTurnSeat,
                turnDirection = room.turnDirection,
                jokerTemplate = joker
            )
            turnRes.onSuccess { outcome ->
                repository.applyTurnOutcome(code, outcome).onSuccess {
                    statusBanner = if (outcome.roundEnded) {
                        "Ronde selesai! Giliran " + botPlayer.name + " menutup ronde."
                    } else {
                        botPlayer.name + " selesai bermain."
                    }
                }.onFailure { err ->
                    statusBanner = "Gagal sinkron giliran bot: " + (err.message ?: "")
                }
            }.onFailure { err ->
                statusBanner = "Error giliran bot: " + (err.message ?: "")
            }
        } finally {
            isExecutingBotTurn = false
        }
    }

    fun applyOutcome(code: String, outcome: TurnActionOutcome, fallbackMsg: String) {
        scope.launch {
            repository.applyTurnOutcome(code, outcome).onSuccess {
                selectedHandCardIds = emptySet()
                selectedDiscardStartIndex = null
                statusBanner = outcome.message.ifBlank { fallbackMsg }
            }.onFailure { err ->
                statusBanner = "Gagal menyimpan aksi: " + (err.message ?: "")
            }
        }
    }

    val currentRoom = roomState
    if (activeRoomCode == null || currentRoom == null) {
        LobbyScreen(
            playerName = playerName,
            onNameChange = { playerName = it },
            joinCodeInput = joinCodeInput,
            onJoinCodeChange = { joinCodeInput = it.filter { ch -> ch.isDigit() }.take(4) },
            statusBanner = statusBanner,
            onCreateRoom = {
                val cleanName = playerName.trim().ifEmpty { "Pemain" }
                scope.launch {
                    val res = repository.createRoom(localPlayerId, cleanName)
                    res.onSuccess { code ->
                        activeRoomCode = code
                        statusBanner = "Room " + code + " dibuat. Bisa tambah bot atau bagikan kode."
                    }.onFailure { err ->
                        statusBanner = "Gagal buat room: " + (err.message ?: "")
                    }
                }
            },
            onJoinRoom = {
                val cleanName = playerName.trim().ifEmpty { "Pemain" }
                val code = joinCodeInput.trim()
                if (code.length != 4) {
                    statusBanner = "Masukkan kode room 4 digit."
                    return@LobbyScreen
                }
                scope.launch {
                    val res = repository.joinRoom(code, localPlayerId, cleanName)
                    res.onSuccess {
                        activeRoomCode = code
                        statusBanner = "Berhasil bergabung ke room " + code + "."
                    }.onFailure { err ->
                        statusBanner = "Gagal gabung room: " + (err.message ?: "")
                    }
                }
            }
        )
    } else if (currentRoom.status == "LOBBY") {
        RoomWaitingScreen(
            room = currentRoom,
            localPlayerId = localPlayerId,
            statusBanner = statusBanner,
            onAddBot = {
                scope.launch {
                    val res = repository.addBotPlayer(currentRoom.roomCode)
                    res.onSuccess {
                        statusBanner = "Bot ditambahkan ke room " + currentRoom.roomCode + "."
                    }.onFailure { err ->
                        statusBanner = "Gagal tambah bot: " + (err.message ?: "")
                    }
                }
            },
            onStartGame = {
                scope.launch {
                    val res = repository.startNewRound(currentRoom.roomCode)
                    res.onSuccess {
                        selectedHandCardIds = emptySet()
                        selectedDiscardStartIndex = null
                        statusBanner = "Ronde dimulai!"
                    }.onFailure { err ->
                        statusBanner = "Gagal mulai ronde: " + (err.message ?: "")
                    }
                }
            },
            onLeaveRoom = {
                activeRoomCode = null
                roomState = null
                selectedHandCardIds = emptySet()
                selectedDiscardStartIndex = null
                statusBanner = "Keluar dari room."
            }
        )
    } else {
        TableScreen(
            room = currentRoom,
            localPlayerId = localPlayerId,
            statusBanner = statusBanner,
            selectedHandCardIds = selectedHandCardIds,
            selectedDiscardStartIndex = selectedDiscardStartIndex,
            onToggleHandCard = { cardId ->
                selectedHandCardIds = if (selectedHandCardIds.contains(cardId)) {
                    selectedHandCardIds - cardId
                } else {
                    selectedHandCardIds + cardId
                }
            },
            onSelectDiscardIndex = { idx ->
                selectedDiscardStartIndex = if (selectedDiscardStartIndex == idx) null else idx
            },
            onDrawClosed = {
                GameActionEngine.drawClosedCard(
                    players = currentRoom.players,
                    activePlayerId = localPlayerId,
                    drawPile = currentRoom.drawPile,
                    discardPile = currentRoom.discardPile,
                    currentTurnSeat = currentRoom.currentTurnSeat,
                    turnDirection = currentRoom.turnDirection
                ).onSuccess { outcome ->
                    applyOutcome(currentRoom.roomCode, outcome, "Ambil kartu tertutup.")
                }.onFailure { err ->
                    statusBanner = err.message ?: "Tidak bisa ambil kartu tertutup."
                }
            },
            onTakeDiscard = {
                val startIdx = selectedDiscardStartIndex
                if (startIdx == null) {
                    statusBanner = "Pilih kartu buangan terlebih dahulu."
                    return@TableScreen
                }
                val joker = currentRoom.jokerTemplate ?: return@TableScreen
                val selectedCards = currentRoom.handCardsFor(localPlayerId)
                    .filter { selectedHandCardIds.contains(it.id) }
                GameActionEngine.takeFromDiscardPile(
                    players = currentRoom.players,
                    activePlayerId = localPlayerId,
                    discardPile = currentRoom.discardPile,
                    drawPile = currentRoom.drawPile,
                    fromIndex = startIdx,
                    handCardsForBottomMeld = selectedCards,
                    currentTurnSeat = currentRoom.currentTurnSeat,
                    turnDirection = currentRoom.turnDirection,
                    jokerTemplate = joker
                ).onSuccess { outcome ->
                    applyOutcome(currentRoom.roomCode, outcome, "Ambil kartu buangan.")
                }.onFailure { err ->
                    statusBanner = err.message ?: "Tidak bisa ambil kartu buangan."
                }
            },
            onPlayMeld = {
                val joker = currentRoom.jokerTemplate ?: return@TableScreen
                val selectedCards = currentRoom.handCardsFor(localPlayerId)
                    .filter { selectedHandCardIds.contains(it.id) }
                if (selectedCards.isEmpty()) {
                    statusBanner = "Pilih kartu di tangan untuk turun set."
                    return@TableScreen
                }
                GameActionEngine.playMeldFromHand(
                    players = currentRoom.players,
                    activePlayerId = localPlayerId,
                    selectedHandCards = selectedCards,
                    discardPile = currentRoom.discardPile,
                    drawPile = currentRoom.drawPile,
                    currentTurnSeat = currentRoom.currentTurnSeat,
                    turnDirection = currentRoom.turnDirection,
                    jokerTemplate = joker
                ).onSuccess { outcome ->
                    applyOutcome(currentRoom.roomCode, outcome, "Set berhasil diturunkan.")
                }.onFailure { err ->
                    statusBanner = err.message ?: "Kombinasi set belum valid."
                }
            },
            onDiscardSelected = {
                val joker = currentRoom.jokerTemplate ?: return@TableScreen
                val selectedCards = currentRoom.handCardsFor(localPlayerId)
                    .filter { selectedHandCardIds.contains(it.id) }
                if (selectedCards.size != 1) {
                    statusBanner = "Pilih tepat 1 kartu di tangan untuk dibuang."
                    return@TableScreen
                }
                GameActionEngine.discardCard(
                    players = currentRoom.players,
                    activePlayerId = localPlayerId,
                    cardToDiscard = selectedCards.first(),
                    drawPile = currentRoom.drawPile,
                    discardPile = currentRoom.discardPile,
                    currentTurnSeat = currentRoom.currentTurnSeat,
                    turnDirection = currentRoom.turnDirection,
                    jokerTemplate = joker
                ).onSuccess { outcome ->
                    applyOutcome(currentRoom.roomCode, outcome, "Kartu dibuang.")
                }.onFailure { err ->
                    statusBanner = err.message ?: "Tidak bisa membuang kartu."
                }
            },
            onNextRoundOrLobby = {
                val isHost = currentRoom.hostId == localPlayerId
                if (isHost) {
                    scope.launch {
                        val res = repository.startNewRound(currentRoom.roomCode)
                        res.onSuccess {
                            selectedHandCardIds = emptySet()
                            selectedDiscardStartIndex = null
                            statusBanner = "Ronde berikutnya dimulai!"
                        }.onFailure { err ->
                            statusBanner = "Gagal mulai ronde baru: " + (err.message ?: "")
                        }
                    }
                } else {
                    statusBanner = "Menunggu Host memulai ronde berikutnya."
                }
            }
        )
    }
}

private fun RoomSnapshot.handCardsFor(playerId: String): List<Card> {
    return players.firstOrNull { it.id == playerId }?.hand ?: emptyList()
}

@Composable
private fun LobbyScreen(
    playerName: String,
    onNameChange: (String) -> Unit,
    joinCodeInput: String,
    onJoinCodeChange: (String) -> Unit,
    statusBanner: String,
    onCreateRoom: () -> Unit,
    onJoinRoom: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("Remi Native Mabar", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(6.dp))
        Text(statusBanner, style = MaterialTheme.typography.bodySmall)
        Spacer(modifier = Modifier.height(16.dp))
        OutlinedTextField(
            value = playerName,
            onValueChange = onNameChange,
            label = { Text("Nama Pemain") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(12.dp))
        Button(
            onClick = onCreateRoom,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Buat Room (Kode 4 Digit)")
        }
        Spacer(modifier = Modifier.height(20.dp))
        OutlinedTextField(
            value = joinCodeInput,
            onValueChange = onJoinCodeChange,
            label = { Text("Kode Room (4 Digit)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedButton(
            onClick = onJoinRoom,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Gabung Room")
        }
    }
}

@Composable
private fun RoomWaitingScreen(
    room: RoomSnapshot,
    localPlayerId: String,
    statusBanner: String,
    onAddBot: () -> Unit,
    onStartGame: () -> Unit,
    onLeaveRoom: () -> Unit
) {
    val isHost = room.hostId == localPlayerId
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
    ) {
        Text("Room Kode: " + room.roomCode, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("Jumlah Pemain: " + room.players.size + " / 10")
        Spacer(modifier = Modifier.height(6.dp))
        Text(statusBanner, style = MaterialTheme.typography.bodySmall)
        Spacer(modifier = Modifier.height(16.dp))

        LazyColumn(modifier = Modifier.weight(1f)) {
            itemsIndexed(room.players) { index, player ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text((index + 1).toString() + ". " + player.name, fontWeight = FontWeight.SemiBold)
                        Text(
                            when {
                                player.id == room.hostId -> "Host"
                                BotTurnExecutor.isBotPlayer(player) -> "Bot"
                                else -> "Pemain"
                            }
                        )
                    }
                }
            }
        }

        if (isHost) {
            OutlinedButton(
                onClick = onAddBot,
                enabled = room.players.size < 10,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Tambah Bot")
            }
            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = onStartGame,
                enabled = room.players.size in 2..10,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Mulai Ronde")
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        OutlinedButton(
            onClick = onLeaveRoom,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Keluar Room")
        }
    }
}

@Composable
private fun TableScreen(
    room: RoomSnapshot,
    localPlayerId: String,
    statusBanner: String,
    selectedHandCardIds: Set<String>,
    selectedDiscardStartIndex: Int?,
    onToggleHandCard: (String) -> Unit,
    onSelectDiscardIndex: (Int) -> Unit,
    onDrawClosed: () -> Unit,
    onTakeDiscard: () -> Unit,
    onPlayMeld: () -> Unit,
    onDiscardSelected: () -> Unit,
    onNextRoundOrLobby: () -> Unit
) {
    val activePlayer = room.players.firstOrNull { it.seatIndex == room.currentTurnSeat }
    val isMyTurn = room.status == "PLAYING" && activePlayer?.id == localPlayerId
    val me: PlayerState? = room.players.firstOrNull { it.id == localPlayerId }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp)
    ) {
        Text(
            "Room " + room.roomCode + " • Ronde " + room.roundNumber + " • " + room.status,
            fontWeight = FontWeight.Bold
        )
        Text("Giliran: " + (activePlayer?.name ?: "-"), style = MaterialTheme.typography.bodyMedium)
        Text(statusBanner, style = MaterialTheme.typography.bodySmall)
        Spacer(modifier = Modifier.height(8.dp))

        room.jokerTemplate?.let { joker ->
            Text("Kartu Contoh Joker: " + joker.rank.label + joker.suit.symbol + " • Dek: " + room.drawPile.size)
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text("Buangan (ketuk untuk pilih):", fontWeight = FontWeight.SemiBold)
        LazyRow(
            contentPadding = PaddingValues(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            itemsIndexed(room.discardPile) { idx, entry ->
                PlayingCardView(
                    card = entry.card,
                    selected = selectedDiscardStartIndex == idx,
                    onClick = { onSelectDiscardIndex(idx) }
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text("Pemain & Skor:", fontWeight = FontWeight.SemiBold)
        room.players.forEach { p ->
            Text(
                p.name + " (Kursi " + p.seatIndex + "): " + p.hand.size + " kartu • Skor " + p.score +
                    if (p.melds.isNotEmpty()) " • Set: " + p.melds.size else ""
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        if (room.status == "ROUND_END") {
            Button(
                onClick = onNextRoundOrLobby,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (room.hostId == localPlayerId) "Mulai Ronde Berikutnya" else "Menunggu Host")
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        Text("Kartu Kamu (" + (me?.hand?.size ?: 0) + "):", fontWeight = FontWeight.SemiBold)
        LazyRow(
            contentPadding = PaddingValues(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(me?.hand ?: emptyList(), key = { it.id }) { card ->
                PlayingCardView(
                    card = card,
                    selected = selectedHandCardIds.contains(card.id),
                    onClick = { onToggleHandCard(card.id) }
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(
                onClick = onDrawClosed,
                enabled = isMyTurn,
                modifier = Modifier.weight(1f)
            ) {
                Text("Ambil Dek")
            }
            Button(
                onClick = onTakeDiscard,
                enabled = isMyTurn,
                modifier = Modifier.weight(1f)
            ) {
                Text("Ambil Buangan (2+1)")
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = onPlayMeld,
                enabled = isMyTurn,
                modifier = Modifier.weight(1f)
            ) {
                Text("Turun Set")
            }
            Button(
                onClick = onDiscardSelected,
                enabled = isMyTurn,
                modifier = Modifier.weight(1f)
            ) {
                Text("Buang Kartu")
            }
        }
    }
}

@Composable
private fun PlayingCardView(
    card: Card,
    selected: Boolean,
    onClick: () -> Unit
) {
    val isRed = card.suit == Suit.HEARTS || card.suit == Suit.DIAMONDS
    val suitColor = if (isRed) Color(0xFFC62828) else Color(0xFF1C1C1C)

    Card(
        border = BorderStroke(
            width = if (selected) 2.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else Color.Gray
        ),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        modifier = Modifier
            .width(64.dp)
            .height(88.dp)
            .clickable { onClick() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(card.rank.label, color = suitColor, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(card.suit.symbol, color = suitColor, fontSize = 22.sp)
            }
            Spacer(modifier = Modifier.width(1.dp))
        }
    }
}
