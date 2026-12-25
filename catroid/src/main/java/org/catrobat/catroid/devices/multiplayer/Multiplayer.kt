/*
 * Catroid: An on-device visual programming system for Android devices
 * Copyright (C) 2010-2022 The Catrobat Team
 * (<http://developer.catrobat.org/credits>)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * An additional term exception under section 7 of the GNU Affero
 * General Public License, version 3, is available at
 * http://developer.catrobat.org/license_additional_term
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package org.catrobat.catroid.devices.multiplayer

import android.bluetooth.BluetoothSocket
import android.util.Log
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothServerSocket
import com.badlogic.gdx.Gdx
import org.apache.commons.lang3.SerializationException
import org.apache.commons.lang3.SerializationUtils
import org.catrobat.catroid.ProjectManager
import org.catrobat.catroid.bluetooth.BluetoothConnectionImpl
import org.catrobat.catroid.bluetooth.ConnectBluetoothDeviceActivity.AcceptThread
import org.catrobat.catroid.bluetooth.base.BluetoothConnection
import org.catrobat.catroid.bluetooth.base.BluetoothDevice
import org.catrobat.catroid.formulaeditor.UserVariable
import org.koin.java.KoinJavaComponent.inject
import java.io.IOException
import java.io.InputStream
import java.io.ObjectInputStream
import java.io.Closeable
import kotlin.concurrent.thread
import java.io.OutputStream
import java.io.Serializable
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors

class Multiplayer : MultiplayerInterface {
    private var connectedThread: Thread? = null
    private var readingStream: InputStream? = null

    @Volatile private var inputStream: InputStream? = null
    @Volatile private var outputStream: OutputStream? = null
    private var bluetoothConnection: BluetoothConnection? = null
    private var bluetoothSocket: BluetoothSocket? = null
    private var acceptThread: AcceptThread? = null

    // Reconexão: endereço do outro celular e qual dos dois esperava a conexão
    private var peerAddress: String? = null
    private var isServer = false
    private var serverSocket: BluetoothServerSocket? = null
    private var reconnectThread: Thread? = null
    private var heartbeatThread: Thread? = null
    @Volatile private var closed = false
    @Volatile private var lastReceived = 0L

    // Sessão (protegida por lock): continua viva quando a conexão cai
    private val lock = Any()
    private val myId = SecureRandom().nextLong()
    private var peerId: Long? = null
    private var ready = true // false depois de uma queda, até o outro dizer o que já recebeu
    private var sent = 0L
    private var received = 0L
    private val lastSet = HashMap<String, Long>()
    private val outbox = ArrayList<MultiplayerVariableMessage>() // ainda não confirmadas
    private val incoming = ConcurrentLinkedQueue<MultiplayerVariableMessage>()
    private val writer = Executors.newSingleThreadExecutor()

    val projectManager: ProjectManager by inject(ProjectManager::class.java)

    override fun getName(): String = "MULTIPLAYER"

    override fun setConnection(connection: BluetoothConnection) {
        bluetoothConnection = connection
        (connection as? BluetoothConnectionImpl)?.bluetoothDevice?.address?.let {
            peerAddress = it
            isServer = false
        }
    }

    fun setBluetoothSocket(bluetoothSocket: BluetoothSocket?) {
        this.bluetoothSocket = bluetoothSocket
        bluetoothSocket?.remoteDevice?.address?.let {
            peerAddress = it
            isServer = true
        }
    }

    fun setAcceptThread(acceptThread: AcceptThread?) {
        this.acceptThread = acceptThread
    }

    override fun getDeviceType(): Class<out BluetoothDevice?> = BluetoothDevice.MULTIPLAYER

    // Desligamento de propósito: não reconecta mais
    override fun disconnect() {
        closed = true
        reconnectThread?.interrupt()
        heartbeatThread?.interrupt()
        try {
            serverSocket?.close()
        } catch (exception: IOException) {
            Log.d(TAG, exception.message, exception)
        }
        closeLink()
        stopAccepting()
    }

    private fun closeLink() {
        bluetoothConnection?.disconnect()
        bluetoothConnection = null
        try {
            bluetoothSocket?.close()
        } catch (exception: IOException) {
            Log.d(TAG, exception.message, exception)
        }
        bluetoothSocket = null
        closeStreams()
    }

    private fun stopAccepting() {
        acceptThread?.let {
            if (it.isAlive) {
                it.interrupt()
                it.cancel()
            }
        }
        acceptThread = null
    }

    fun closeStreams() {
        try {
            inputStream?.close()
            inputStream = null
        } catch (exception: IOException) {
            Log.d(TAG, exception.message, exception)
        }

        try {
            outputStream?.close()
            outputStream = null
        } catch (exception: IOException) {
            Log.d(TAG, exception.message, exception)
        }
    }

    override fun isAlive(): Boolean = !(inputStream == null || outputStream == null)

    override fun getBluetoothDeviceUUID(): UUID = MULTIPLAYER_UUID

    override fun initialise() = Unit

    override fun start() {
        synchronized(lock) {
            val stream = inputStream ?: return
            if (connectedThread?.isAlive == true && readingStream === stream) return
            readingStream = stream
            lastReceived = System.currentTimeMillis()
            stopAccepting()
            connectedThread = thread { read(stream) }
            write(control(HELLO))
            startHeartbeat()
        }
    }

    override fun pause() = Unit

    override fun destroy() = Unit

    private fun read(stream: InputStream) {
        while (readingStream === stream) {
            try {
                val message = ObjectInputStream(stream).readObject() as? MultiplayerVariableMessage
                lastReceived = System.currentTimeMillis()
                message?.let { receive(it) }
            } catch (exception: IOException) {
                Log.d(TAG, "Input stream was disconnected", exception)
                connectionLost(stream)
                break
            } catch (exception: ClassNotFoundException) {
                Log.d(TAG, "Unknown message", exception)
            }
        }
    }

    private fun receive(message: MultiplayerVariableMessage) {
        synchronized(lock) {
            val known = peerId
            if (known != null && known != message.sender) newSession() // o outro fechou e abriu o app
            if (known == message.sender) outbox.removeAll { it.seq <= message.seen }
            peerId = message.sender
            if (message.kind == HELLO && !ready) {
                outbox.forEach { write(it) } // reenvia só o que o outro não recebeu
                ready = true
            }
        }
        if (message.kind == SET || message.kind == ADD) applyMessage(message)
    }

    private fun newSession() {
        sent = 0L
        received = 0L
        lastSet.clear()
        outbox.clear()
        incoming.clear()
        ready = true
    }

    private fun startHeartbeat() {
        if (heartbeatThread?.isAlive == true) return
        heartbeatThread = thread(isDaemon = true) {
            while (!closed) {
                try {
                    Thread.sleep(BEAT_MS)
                } catch (exception: InterruptedException) {
                    break
                }
                val stream = inputStream ?: continue
                if (System.currentTimeMillis() - lastReceived > SILENCE_MS) {
                    connectionLost(stream)
                } else {
                    synchronized(lock) { if (ready) write(control(ACK)) }
                }
            }
        }
    }

    private fun connectionLost(stream: Closeable) {
        synchronized(lock) {
            if (stream !== inputStream && stream !== outputStream) return // conexão antiga
            if (peerAddress == null) {
                disconnect()
                return
            }
            ready = false
            closeLink()
            if (!closed && reconnectThread == null) reconnectThread = thread { reconnect() }
        }
    }

    private fun reconnect() {
        val giveUpAt = System.currentTimeMillis() + GIVE_UP_MS
        while (!closed && System.currentTimeMillis() < giveUpAt) {
            try {
                if (BluetoothAdapter.getDefaultAdapter().isEnabled && (if (isServer) accept() else dial())) return
            } catch (exception: IOException) {
                Log.d(TAG, "Reconnect failed", exception)
            } catch (exception: RuntimeException) {
                // ex.: permissão de Bluetooth negada; tenta de novo em vez de desistir
                Log.d(TAG, "Reconnect error", exception)
            }
            try {
                Thread.sleep(RETRY_MS)
            } catch (exception: InterruptedException) {
                return
            }
        }
        if (!closed) disconnect()
    }

    private fun accept(): Boolean {
        val server = BluetoothAdapter.getDefaultAdapter()
            .listenUsingRfcommWithServiceRecord("NewCatroid", MULTIPLAYER_UUID)
        serverSocket = server
        val socket = try {
            server.accept(ACCEPT_MS)
        } finally {
            server.close()
        }
        if (socket.remoteDevice.address != peerAddress) {
            socket.close()
            return false
        }
        val input = socket.inputStream
        val output = socket.outputStream
        adopt {
            setBluetoothSocket(socket)
            setStreams(input, output)
        }
        return true
    }

    private fun dial(): Boolean {
        val address = peerAddress ?: return false
        val connection = BluetoothConnectionImpl(address, MULTIPLAYER_UUID)
        if (connection.connect() != BluetoothConnection.State.CONNECTED) {
            connection.disconnect()
            return false
        }
        val input = connection.inputStream
        val output = connection.outputStream
        adopt {
            setConnection(connection)
            setStreams(input, output)
        }
        return true
    }

    private fun adopt(open: () -> Unit) {
        synchronized(lock) {
            open()
            reconnectThread = null
            if (closed) closeLink() else start()
        }
    }

    override fun sendChangedMultiplayerVariables(multiplayerVariable: UserVariable?) {
        val variable = multiplayerVariable ?: return
        send(variable.name, variable.value, SET)
    }

    override fun sendMultiplayerVariableChange(multiplayerVariable: UserVariable?, amount: Double) {
        val variable = multiplayerVariable ?: return
        send(variable.name, amount, ADD)
    }

    private fun send(name: String, value: Any, kind: Int) {
        synchronized(lock) {
            if (closed) return
            sent++
            if (kind == SET) {
                lastSet[name] = sent
                outbox.removeAll { it.name == name } // só o valor mais novo interessa
            }
            val message = MultiplayerVariableMessage(name, value, kind, myId, received, sent)
            outbox.add(message)
            if (ready) write(message)
        }
    }

    private fun control(kind: Int) = MultiplayerVariableMessage("", "", kind, myId, received)

    private fun write(message: MultiplayerVariableMessage) {
        val stream = outputStream ?: return
        writer.execute {
            try {
                stream.write(SerializationUtils.serialize(message))
                stream.flush()
            } catch (exception: IOException) {
                Log.d(TAG, "Error occurred when sending data", exception)
                connectionLost(stream)
            } catch (exception: SerializationException) {
                Log.d(TAG, "Value cannot be sent", exception)
            }
        }
    }

    override fun getChangedMultiplayerVariables(receivedData: ByteArray?) {
        try {
            applyMessage(SerializationUtils.deserialize<MultiplayerVariableMessage>(receivedData))
        } catch (_: SerializationException) {
            return
        }
    }

    private fun applyMessage(message: MultiplayerVariableMessage?) {
        incoming.add(message ?: return)
        // aplica na thread do jogo; a fila garante que nada se perde se o palco estiver fechado
        Gdx.app?.postRunnable { applyIncoming() } ?: applyIncoming()
    }

    private fun applyIncoming() {
        synchronized(lock) {
            while (true) {
                val message = incoming.poll() ?: break
                if (message.seq != 0L) {
                    if (message.seq <= received) continue // repetida pelo reenvio
                    received = message.seq
                }
                val variable = projectManager.currentProject.getMultiplayerVariable(message.name) ?: continue
                // o outro celular ainda não tinha visto o meu último "definir" quando mandou isto?
                val crossed = (lastSet[message.name] ?: 0L) > message.seen
                if (message.kind == ADD) {
                    if (!crossed) {
                        variable.value = (variable.value as? Double ?: 0.0) + (message.value as? Double ?: 0.0)
                    }
                } else if (!crossed || message.sender > myId) {
                    variable.value = message.value
                    lastSet.remove(message.name)
                }
            }
        }
    }

    override fun setStreams(inputStream: InputStream?, outputStream: OutputStream?) {
        synchronized(lock) {
            this.inputStream = inputStream
            this.outputStream = outputStream
        }
    }

    companion object {
        val MULTIPLAYER_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private val TAG = Multiplayer::class.simpleName
        private const val SET = 0
        private const val ADD = 1
        private const val HELLO = 2
        private const val ACK = 3
        private const val BEAT_MS = 1000L
        private const val SILENCE_MS = 10000L
        private const val RETRY_MS = 2000L
        private const val ACCEPT_MS = 10000
        private const val GIVE_UP_MS = 300000L
    }
}

class MultiplayerVariableMessage internal constructor(
    val name: String,
    val value: Any,
    val kind: Int = 0,
    val sender: Long = 0L,
    val seen: Long = 0L,
    val seq: Long = 0L
) : Serializable {
    companion object {
        private const val serialVersionUID = 4L
    }
}
