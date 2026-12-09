// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// with the License.  You may obtain a copy of the License at
//
//   http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.
package com.cloud.agent.resource.virtualnetwork;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import static org.junit.Assert.fail;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import javax.naming.ConfigurationException;

import org.joda.time.Duration;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.routing.NetworkElementCommand;
import com.cloud.utils.ExecutionResult;

import org.apache.cloudstack.vm.bootgroup.readiness.InstanceReadinessCheckAnswer;
import org.apache.cloudstack.vm.bootgroup.readiness.InstanceReadinessCheckCommand;

@RunWith(MockitoJUnitRunner.class)
public class InstanceReadinessCheckExecutionTest {

    private static final String ROUTER_IP = "169.254.3.4";

    VirtualRoutingResource resource;
    VirtualRouterDeployer deployer;

    @Before
    public void setUp() throws ConfigurationException {
        deployer = mock(VirtualRouterDeployer.class);
        when(deployer.prepareCommand(any(NetworkElementCommand.class))).thenAnswer(invocation -> {
            NetworkElementCommand cmd = invocation.getArgument(0);
            cmd.setRouterAccessIp(ROUTER_IP);
            return new ExecutionResult(true, null);
        });
        when(deployer.cleanupCommand(any(NetworkElementCommand.class))).thenReturn(new ExecutionResult(true, null));
        when(deployer.executeInVR(anyString(), anyString(), anyString(), any(Duration.class))).thenReturn(new ExecutionResult(true, "out&&err&&0"));

        resource = new VirtualRoutingResource(deployer);
        resource.configure("VRResource", new HashMap<>());
    }

    @Test
    public void zeroWaitIsFlooredToOneSecondTimeout() {
        InstanceReadinessCheckCommand cmd = new InstanceReadinessCheckCommand("10.1.1.5", false);
        cmd.setWait(0);

        resource.executeRequest(cmd);

        ArgumentCaptor<Duration> captor = ArgumentCaptor.forClass(Duration.class);
        org.mockito.Mockito.verify(deployer).executeInVR(eq(ROUTER_IP), anyString(), anyString(), captor.capture());
        assertEquals(1L, captor.getValue().getStandardSeconds());
    }

    @Test
    public void positiveWaitIsUsedAsTimeoutSeconds() {
        InstanceReadinessCheckCommand cmd = new InstanceReadinessCheckCommand("10.1.1.5", false);
        cmd.setWait(5);

        resource.executeRequest(cmd);

        ArgumentCaptor<Duration> captor = ArgumentCaptor.forClass(Duration.class);
        org.mockito.Mockito.verify(deployer).executeInVR(eq(ROUTER_IP), anyString(), anyString(), captor.capture());
        assertEquals(5L, captor.getValue().getStandardSeconds());
    }

    @Test
    public void pingCommandOmitsPortFromArgs() {
        InstanceReadinessCheckCommand cmd = new InstanceReadinessCheckCommand("10.1.1.5", false);

        resource.executeRequest(cmd);

        ArgumentCaptor<String> argsCaptor = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(deployer).executeInVR(eq(ROUTER_IP), anyString(), argsCaptor.capture(), any(Duration.class));
        assertEquals("ping 10.1.1.5", argsCaptor.getValue());
    }

    @Test
    public void portCheckCommandIncludesPortInArgs() {
        InstanceReadinessCheckCommand cmd = new InstanceReadinessCheckCommand("10.1.1.5", 8080, false);

        resource.executeRequest(cmd);

        ArgumentCaptor<String> argsCaptor = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(deployer).executeInVR(eq(ROUTER_IP), anyString(), argsCaptor.capture(), any(Duration.class));
        assertEquals("portcheck 10.1.1.5 8080", argsCaptor.getValue());
    }

    @Test
    public void resultIsWrappedInInstanceReadinessCheckAnswer() {
        InstanceReadinessCheckCommand cmd = new InstanceReadinessCheckCommand("10.1.1.5", false);

        Answer answer = resource.executeRequest(cmd);

        org.junit.Assert.assertTrue(answer instanceof InstanceReadinessCheckAnswer);
        assertEquals("0", ((InstanceReadinessCheckAnswer) answer).getExecutionDetails().get(InstanceReadinessCheckAnswer.EXITCODE));
    }

    /**
     * A query command (this one) must not queue up behind another in-flight command's per-router
     * lock — it is read-only and should be dispatched on a lock-free path instead. Simulates a slow
     * config push on the same router by holding that router's lock on another thread first.
     */
    @Test(timeout = 10000)
    @SuppressWarnings("unchecked")
    public void doesNotBlockOnAnotherCommandsRouterLock() throws Exception {
        String routerName = "r-under-test";
        Field lockMapField = VirtualRoutingResource.class.getDeclaredField("_vrLockMap");
        lockMapField.setAccessible(true);
        Map<String, Lock> lockMap = (Map<String, Lock>) lockMapField.get(resource);
        Lock routerLock = new ReentrantLock();
        lockMap.put(routerName, routerLock);

        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            routerLock.lock();
            lockHeld.countDown();
            try {
                releaseLock.await();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                routerLock.unlock();
            }
        });
        holder.start();
        // executeRequest() runs on its own thread, bounded by a timed get() below, rather than
        // directly on this test method's thread -- a plain ReentrantLock.lock() ignores interrupts,
        // so if the lock-bypass regresses and this call genuinely blocks on routerLock, nothing
        // this method's own finally does could ever unblock it in time if it were waited on inline.
        // Bounding the wait instead means a regression fails this test with a clear message *and*
        // still reaches the finally below, which releases the holder thread so the lock -- and
        // eventually the abandoned request thread once it finally acquires it -- clean up instead
        // of leaking for the rest of the JVM's life.
        ExecutorService requestExecutor = Executors.newSingleThreadExecutor();
        try {
            assertTrue(lockHeld.await(5, TimeUnit.SECONDS));

            InstanceReadinessCheckCommand cmd = new InstanceReadinessCheckCommand("10.1.1.5", false);
            cmd.setAccessDetail(NetworkElementCommand.ROUTER_NAME, routerName);

            Future<Answer> future = requestExecutor.submit(() -> resource.executeRequest(cmd));
            Answer answer;
            try {
                answer = future.get(5, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                fail("a query command must be dispatched without waiting on another command's router lock -- "
                        + "executeRequest() did not return within 5s, so it is blocked on the router lock");
                return;
            }

            assertTrue("a query command must be dispatched without waiting on another command's router lock",
                    answer instanceof InstanceReadinessCheckAnswer);
        } finally {
            releaseLock.countDown();
            holder.join(5000);
            requestExecutor.shutdownNow();
        }
    }
}
