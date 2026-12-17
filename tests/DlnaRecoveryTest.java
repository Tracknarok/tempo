package com.cappielloantonio.tempo.dlna;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URL;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class DlnaRecoveryTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void testPolicy() {
        DlnaRecovery active = new DlnaRecovery();
        check(active.shouldStopOnRelease(), "ordinary release attempts Stop");
        check(active.abandon(), "explicit emergency return works without an earlier Stop");
        check(active.isAbandoned(), "explicit abandonment marked");
        check(!active.abandon(), "cannot force twice");
        check(!active.shouldStopOnRelease(), "never send a late Stop after forced return");

        DlnaRecovery pending = new DlnaRecovery();
        pending.beginStop();
        check(pending.abandon(), "emergency return works while Stop pending");
        pending.stopConfirmed();
        pending.stopFailed();
        pending.newTransportCommand();
        check(pending.isAbandoned(), "late callbacks cannot resurrect abandoned session");

        DlnaRecovery normal = new DlnaRecovery();
        normal.beginStop();
        normal.stopFailed();
        check(normal.isStopFailed(), "failed Stop recorded");
        check(normal.shouldStopOnRelease(), "no abandonment without consent");
        normal.beginStop();
        check(!normal.isStopFailed(), "retry clears failure");
        normal.stopConfirmed();
        check(!normal.isStopFailed(), "confirmed stop uses ordinary handoff");
        normal.beginStop();
        normal.stopFailed();
        normal.newTransportCommand();
        check(!normal.isStopFailed(), "new transport action clears prior Stop failure");
    }

    private static HttpServer renderer() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> DlnaClientTest.response(ex, 200, DlnaClientTest.BASE_DESC));
        return server;
    }

    private static void testRendererShutdown() throws Exception {
        HttpServer server = renderer();
        server.createContext("/av", ex -> DlnaClientTest.response(ex, 200, "<Envelope><Body/></Envelope>"));
        server.start();
        DlnaRecovery unreachable = new DlnaRecovery();
        DlnaClient client = new DlnaClient(new URL("http://127.0.0.1:" + server.getAddress().getPort() + "/"),
                unreachable::isAbandoned);
        try {
            client.discover();
            client.play();
        } finally {
            server.stop(0);
        }
        unreachable.beginStop();
        try {
            client.stop();
            throw new AssertionError("Stop succeeded after receiver shut down");
        } catch (IOException expected) {
            unreachable.stopFailed();
        }
        check(unreachable.isStopFailed(), "dead renderer Stop failed");
        check(unreachable.abandon(), "explicit local return after dead renderer");
        check(!unreachable.shouldStopOnRelease(), "no delayed Stop against vanished renderer");
    }

    private static void testCancellationDuringSlowRequest() throws Exception {
        HttpServer server = renderer();
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch unblock = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        server.createContext("/av", ex -> {
            requests.incrementAndGet();
            arrived.countDown();
            try {
                check(unblock.await(4, TimeUnit.SECONDS), "mock server release");
                DlnaClientTest.response(ex, 200, "<Envelope><Body/></Envelope>");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                ex.close();
            }
        });
        server.start();
        ExecutorService worker = Executors.newSingleThreadExecutor();
        DlnaRecovery recovery = new DlnaRecovery();
        DlnaClient client = new DlnaClient(new URL("http://127.0.0.1:" + server.getAddress().getPort() + "/"),
                recovery::isAbandoned);
        try {
            client.discover();
            Future<?> inFlight = worker.submit(() -> {
                try {
                    client.stop();
                    throw new AssertionError("late response incorrectly accepted");
                } catch (IOException expected) {
                    // Existing request may complete remotely, but the result must be discarded.
                } catch (Exception e) { throw new RuntimeException(e); }
                try {
                    client.play();
                    throw new AssertionError("new Play sent after abandonment");
                } catch (IOException expected) {
                    // Cancellation gate must prevent subsequent HTTP/SOAP requests.
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            check(arrived.await(4, TimeUnit.SECONDS), "Stop is in flight");
            recovery.beginStop();
            check(recovery.abandon(), "force return while response deliberately withheld");
            check(!recovery.shouldStopOnRelease(), "release must not send another Stop");
            unblock.countDown();
            inFlight.get(5, TimeUnit.SECONDS);
            check(requests.get() == 1, "no second remote command after cancellation");
        } finally {
            unblock.countDown();
            worker.shutdownNow();
            server.stop(0);
        }
    }

    public static void main(String[] args) throws Exception {
        testPolicy();
        testRendererShutdown();
        testCancellationDuringSlowRequest();
        System.out.println("PASS: emergency return without Stop, dead renderer, pending Stop, late response cancellation.");
    }
}
