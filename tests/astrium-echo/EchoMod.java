package fixture.echo;

import astrium.ClientMod;
import astrium.Events;
import astrium.Networking;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class EchoMod implements ClientMod {
    private long tick;
    private long receivedTick;
    private boolean transmitted;
    private boolean received;
    private boolean finished;
    private Thread clientThread;
    private Path trigger;

    @Override
    public void onInitializeClient() {
        trigger = Path.of(System.getProperty("astrium.echo.trigger")).toAbsolutePath();
        Networking.registerReceiver(EchoBytes.CHANNEL, this::receive);
        Events.onJoin(() -> {
            clientThread = Thread.currentThread();
            System.out.println("[astrium-echo-client] JOIN thread=" + clientThread.getName());
        });
        Events.onClientTick(this::tick);
    }

    private void tick() {
        ++tick;
        if (finished || clientThread == null) {
            return;
        }
        if (Thread.currentThread() != clientThread) {
            fail("tick ran off the join callback thread");
            return;
        }
        if (received) {
            finished = true;
            System.out.println("[astrium-echo-client] PASS tick=" + tick + " afterReceiveTick="
                    + receivedTick + " thread=" + clientThread.getName());
            return;
        }
        if (!transmitted && Files.isRegularFile(trigger)) {
            transmitted = true;
            byte[] registration = (EchoBytes.CHANNEL + "\0").getBytes(StandardCharsets.UTF_8);
            if (!Networking.sendToServerChecked(EchoBytes.REGISTER, registration)) {
                fail("register API send failed");
                return;
            }
            System.out.println("[astrium-echo-client] REGISTER tick=" + tick + " "
                    + EchoBytes.describe(registration));
            byte[] challenge = EchoBytes.challenge();
            if (!Networking.sendToServerChecked(EchoBytes.CHANNEL, challenge)) {
                fail("payload API send failed");
                return;
            }
            System.out.println("[astrium-echo-client] SEND tick=" + tick + " " + EchoBytes.describe(challenge));
        }
    }

    private void receive(byte[] bytes) {
        if (!transmitted || received || finished || Thread.currentThread() != clientThread
                || !Arrays.equals(bytes, EchoBytes.challenge())) {
            fail("unexpected echo callback thread=" + Thread.currentThread().getName()
                    + " expectedThread=" + clientThread + " " + EchoBytes.describe(bytes));
            return;
        }
        receivedTick = tick;
        received = true;
        System.out.println("[astrium-echo-client] RECEIVE tick=" + tick + " thread=" + clientThread.getName()
                + " " + EchoBytes.describe(bytes));
    }

    private void fail(String reason) {
        finished = true;
        System.err.println("[astrium-echo-client] FAIL " + reason);
    }
}
