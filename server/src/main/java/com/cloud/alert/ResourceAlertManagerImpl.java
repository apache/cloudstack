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

package com.cloud.alert;

import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import jakarta.inject.Inject;
import javax.naming.ConfigurationException;

import org.apache.cloudstack.acl.ControlledEntity;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.Configurable;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.managed.context.ManagedContextRunnable;
import com.cloud.alert.dao.ResourceAlertDao;
import com.cloud.alert.dao.ResourceAlertRuleDao;
import com.cloud.alert.dao.ResourceAlertRuleWebhookDao;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.utils.identity.ManagementServerNode;
import org.apache.cloudstack.utils.mailing.MailAddress;
import org.apache.cloudstack.utils.mailing.SMTPMailProperties;
import org.apache.cloudstack.utils.mailing.SMTPMailSender;
import org.apache.cloudstack.webhook.WebhookHelper;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;

import com.cloud.cluster.ManagementServerHostVO;
import com.cloud.cluster.dao.ManagementServerHostDao;
import com.cloud.domain.DomainVO;
import com.cloud.domain.dao.DomainDao;
import com.cloud.event.AlertGenerator;
import com.cloud.exception.PermissionDeniedException;
import com.cloud.host.Host;
import com.cloud.host.HostStats;
import com.cloud.host.HostVO;
import com.cloud.host.Status;
import com.cloud.host.dao.HostDao;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.resource.ResourceState;
import com.cloud.server.ResourceTag;
import com.cloud.server.StatsCollector;
import com.cloud.storage.Storage;
import com.cloud.storage.StorageStats;
import com.cloud.storage.StoragePoolStatus;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeStats;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.tags.dao.ResourceTagDao;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.AccountVO;
import com.cloud.user.dao.AccountDao;
import com.cloud.utils.Pair;
import com.cloud.utils.component.ComponentContext;
import com.cloud.utils.component.ManagerBase;
import com.cloud.utils.db.GlobalLock;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VmStats;
import com.cloud.vm.dao.UserVmDao;
import com.google.gson.JsonObject;

public class ResourceAlertManagerImpl extends ManagerBase implements ResourceAlertManager, Configurable {

    static final String ALERT_EVENT_TYPE = "RESOURCE.ALERT";

    static final ConfigKey<Integer> EVAL_INTERVAL = new ConfigKey<>("Advanced", Integer.class,
            "resource.alert.evaluation.interval", "60",
            "Interval in seconds between resource alert rule evaluations", false);

    public static final ConfigKey<Integer> RULES_PER_ACCOUNT_LIMIT = new ConfigKey<>("Advanced", Integer.class,
            "resource.alert.per.user.limit", "20",
            "Maximum number of resource alert rules an account can own; -1 = unlimited", true, ConfigKey.Scope.Account);

    static final ConfigKey<Integer> HISTORY_RETENTION_DAYS = new ConfigKey<>("Advanced", Integer.class,
            "resource.alert.history.retention.days", "30",
            "Number of days to keep fired resource alerts; -1 keeps them forever", true);

    public static final ConfigKey<Integer> DEFAULT_RESET_INTERVAL = new ConfigKey<>("Advanced", Integer.class,
            "resource.alert.repeat.interval.default", "600",
            "Default minimum seconds between repeat firings of a resource alert rule, used when a rule does not set one", true);

    @Inject ResourceAlertRuleDao ruleDao;
    @Inject ResourceAlertDao alertDao;
    @Inject ResourceAlertRuleWebhookDao ruleWebhookDao;
    @Inject UserVmDao userVmDao;
    @Inject HostDao hostDao;
    @Inject PrimaryDataStoreDao storagePoolDao;
    @Inject VolumeDao volumeDao;
    @Inject StatsCollector statsCollector;
    @Inject ConfigurationDao configDao;
    @Inject ResourceTagDao resourceTagDao;
    @Inject AccountDao accountDao;
    @Inject AccountManager accountManager;
    @Inject DomainDao domainDao;
    @Inject ManagementServerHostDao managementServerHostDao;

    private ScheduledExecutorService executor;
    static final int EMAIL_QUEUE_SIZE = 100;
    static final long COOLDOWN_TOLERANCE_MILLIS = 5000L;

    // One sender and a bounded queue, so a slow mail server or an alert storm can't pile up threads.
    ExecutorService emailExecutor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(EMAIL_QUEUE_SIZE), r -> {
                Thread t = new Thread(r, "ResourceAlertEmailSender");
                t.setDaemon(true);
                return t;
            }, (r, e) -> logger.warn("Dropping resource alert email as {} emails are already waiting to be sent", EMAIL_QUEUE_SIZE));

    private final Map<Long, VmStats> vmStatsCache = new HashMap<>();
    private final Map<String, NetworkReading> hostNetworkReadings = new HashMap<>();

    private SMTPMailSender mailSender;
    private String[] emailRecipients;
    private String senderAddress;

    @Override
    public boolean configure(String name, Map<String, Object> params) throws ConfigurationException {
        String emailList = configDao.getValue("alert.email.addresses");
        if (StringUtils.isNotBlank(emailList)) {
            emailRecipients = emailList.split(",");
        }
        senderAddress = configDao.getValue("alert.email.sender");

        Map<String, String> smtpConfigs = new HashMap<>();
        for (String key : new String[]{
                "alert.smtp.host", "alert.smtp.port", "alert.smtp.useAuth",
                "alert.smtp.username", "alert.smtp.password", "alert.smtp.useStartTLS",
                "alert.smtp.enabledSecurityProtocols", "alert.smtp.timeout", "alert.smtp.connectiontimeout"}) {
            String val = configDao.getValue(key);
            if (val != null) smtpConfigs.put(key, val);
        }
        mailSender = new SMTPMailSender(smtpConfigs, "alert.smtp");

        return super.configure(name, params);
    }

    @Override
    public boolean start() {
        int interval = getEvaluationInterval();
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ResourceAlertEvaluator");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleAtFixedRate(new EvaluationTask(), interval, interval, TimeUnit.SECONDS);
        return true;
    }

    Integer configuredEvaluationInterval() {
        return EVAL_INTERVAL.value();
    }

    int getEvaluationInterval() {
        Integer interval = configuredEvaluationInterval();
        if (interval == null || interval < 1) {
            logger.warn("Invalid {} value {}, using {} seconds", EVAL_INTERVAL.key(), interval, EVAL_INTERVAL.defaultValue());
            return Integer.parseInt(EVAL_INTERVAL.defaultValue());
        }
        return interval;
    }

    @Override
    public boolean stop() {
        if (executor != null) {
            executor.shutdown();
        }
        emailExecutor.shutdown();
        return true;
    }

    @Override
    public void evaluateRules() {
        vmStatsCache.clear();
        try {
            List<ResourceAlertRuleVO> rules = ruleDao.listActive();
            for (ResourceAlertRuleVO rule : rules) {
                // One broken rule must not stop the others from being checked.
                try {
                    if (isOrphaned(rule)) {
                        logger.info("Removing resource alert rule {} as its owner or resource is gone, or the owner lost access to the resource", rule.getUuid());
                        alertDao.removeByAlertRuleId(rule.getId());
                        ruleDao.remove(rule.getId());
                        continue;
                    }
                    if (ResourceAlertRule.State.Disabled.equals(rule.getState())) {
                        continue;
                    }
                    evaluateRule(rule);
                } catch (Exception e) {
                    logger.warn("Failed to evaluate resource alert rule {}", rule.getUuid(), e);
                }
            }
        } finally {
            vmStatsCache.clear();
        }
    }

    // Several rules can watch the same VM, so its stats are read once per run.
    private VmStats getVmStats(long vmId) {
        if (!vmStatsCache.containsKey(vmId)) {
            vmStatsCache.put(vmId, statsCollector.getRecentVmStats(vmId));
        }
        return vmStatsCache.get(vmId);
    }

    boolean isOrphaned(ResourceAlertRuleVO rule) {
        AccountVO owner = accountDao.findById(rule.getAccountId());
        if (owner == null) {
            return true;
        }
        Long resourceId = rule.getResourceId();
        if (resourceId == null) {
            return false;
        }
        switch (rule.getResourceType()) {
            case VirtualMachine:
                return !ownerCanAccess(owner, userVmDao.findById(resourceId));
            case Volume:
                return !ownerCanAccess(owner, volumeDao.findById(resourceId));
            case Host:
                return hostDao.findById(resourceId) == null;
            case StoragePool:
                return storagePoolDao.findById(resourceId) == null;
            default:
                return false;
        }
    }

    // A VM can move to another account or its owner can leave a project, so access is checked on every run.
    private boolean ownerCanAccess(Account owner, ControlledEntity resource) {
        if (resource == null) {
            return false;
        }
        try {
            accountManager.checkAccess(owner, null, false, resource);
            return true;
        } catch (PermissionDeniedException e) {
            return false;
        }
    }

    // Stopped VMs and hosts or pools out of service report stale or zero stats.
    boolean isInService(ResourceAlertRule.ResourceType type, long resourceId) {
        switch (type) {
            case VirtualMachine: {
                UserVmVO vm = userVmDao.findById(resourceId);
                return vm != null && VirtualMachine.State.Running.equals(vm.getState());
            }
            case Volume: {
                VolumeVO volume = volumeDao.findById(resourceId);
                return volume != null && Volume.State.Ready.equals(volume.getState());
            }
            case Host: {
                HostVO host = hostDao.findById(resourceId);
                return host != null && Status.Up.equals(host.getStatus()) && !ResourceState.isMaintenanceState(host.getResourceState());
            }
            case StoragePool: {
                StoragePoolVO pool = storagePoolDao.findById(resourceId);
                return pool != null && StoragePoolStatus.Up.equals(pool.getStatus());
            }
            default:
                return false;
        }
    }

    // Every management server collects stats for all hosts, so only one may evaluate or alerts fire once per server.
    boolean isEvaluatingServer() {
        ManagementServerHostVO msHost = managementServerHostDao.findOneByLongestRuntime();
        return msHost != null && msHost.getMsid() == ManagementServerNode.getManagementServerId();
    }

    // Alerts still inside a rule's cooldown are kept, as the cooldown is read from the last alert.
    void removeExpiredAlerts() {
        int days = HISTORY_RETENTION_DAYS.value();
        if (days < 0) {
            return;
        }
        long longestCooldownSeconds = ruleDao.listActive().stream()
                .mapToLong(ResourceAlertRuleVO::getResetInterval)
                .max().orElse(0L);
        long keepMillis = Math.max(TimeUnit.DAYS.toMillis(days), TimeUnit.SECONDS.toMillis(longestCooldownSeconds));
        int removed = alertDao.removeOlderThan(new Date(System.currentTimeMillis() - keepMillis));
        if (removed > 0) {
            logger.debug("Removed {} resource alerts older than {} days", removed, days);
        }
    }

    void removeStaleWebhookLinks() {
        int removed = ruleWebhookDao.removeLinksToRemovedWebhooks();
        if (removed > 0) {
            logger.debug("Removed {} resource alert rule links to deleted webhooks", removed);
        }
    }

    class EvaluationTask extends ManagedContextRunnable {
        @Override
        protected void runInContext() {
            GlobalLock lock = GlobalLock.getInternLock("ResourceAlertEvaluation");
            try {
                if (!lock.lock(5)) {
                    return;
                }
                try {
                    if (isEvaluatingServer()) {
                        evaluateRules();
                        removeExpiredAlerts();
                        removeStaleWebhookLinks();
                    }
                } finally {
                    lock.unlock();
                }
            } catch (Exception e) {
                logger.warn("Failed to evaluate resource alert rules", e);
            } finally {
                lock.releaseRef();
            }
        }
    }

    private void evaluateRule(ResourceAlertRuleVO rule) {
        ResourceAlertMetric metric = ResourceAlertMetric.valueOf(rule.getMetric());
        boolean isGeneric = rule.getResourceId() == null;
        for (Long resourceId : getResourceIds(rule)) {
            try {
                if (checksServiceState(rule) && !isInService(rule.getResourceType(), resourceId)) continue;
                if (isGeneric) {
                    if (isOptedOut(rule.getResourceType(), resourceId)) continue;
                    if (ruleDao.existsSpecificRule(rule.getResourceType(), rule.getMetric(), resourceId, rule.getAccountId())) continue;
                }
                Double value = getMetricValue(rule.getResourceType(), metric, resourceId);
                if (value == null || value < 0) {
                    continue;
                }
                if (rule.getCondition().evaluate(value, rule.getThreshold())
                        && canFire(rule.getId(), resourceId, rule.getResetInterval())) {
                    fireAlert(rule, resourceId, value);
                }
            } catch (Exception e) {
                logger.warn("Failed to evaluate resource alert rule {} for resource {}", rule.getUuid(), resourceId, e);
            }
        }
    }

    private boolean isOptedOut(ResourceAlertRule.ResourceType type, long resourceId) {
        ResourceTag.ResourceObjectType objType = null;
        if (type == ResourceAlertRule.ResourceType.VirtualMachine) {
            objType = ResourceTag.ResourceObjectType.UserVm;
        } else if (type == ResourceAlertRule.ResourceType.Volume) {
            objType = ResourceTag.ResourceObjectType.Volume;
        }
        if (objType == null) return false;
        ResourceTag tag = resourceTagDao.findByKey(resourceId, objType, "resource.alert.opt.out");
        return tag != null && "true".equalsIgnoreCase(tag.getValue());
    }

    // All-resources VM and volume rules already list only running VMs and ready volumes.
    private boolean checksServiceState(ResourceAlertRuleVO rule) {
        return rule.getResourceId() != null
                || ResourceAlertRule.ResourceType.Host.equals(rule.getResourceType())
                || ResourceAlertRule.ResourceType.StoragePool.equals(rule.getResourceType());
    }

    private List<Long> getResourceIds(ResourceAlertRuleVO rule) {
        if (rule.getResourceId() != null) {
            return Collections.singletonList(rule.getResourceId());
        }
        switch (rule.getResourceType()) {
            case VirtualMachine: {
                Pair<Long, List<Long>> scope = getGenericRuleScope(rule);
                return scope == null ? Collections.emptyList() : userVmDao.listIdsByAccountOrDomainsAndState(
                        scope.first(), scope.second(), VirtualMachine.State.Running);
            }
            case Volume: {
                Pair<Long, List<Long>> scope = getGenericRuleScope(rule);
                return scope == null ? Collections.emptyList() : volumeDao.listUserVolumeIdsByAccountOrDomainsAndState(
                        scope.first(), scope.second(), Volume.State.Ready);
            }
            case Host:
                return hostDao.listAll().stream()
                        .filter(h -> Host.Type.Routing.equals(h.getType()))
                        .map(h -> h.getId())
                        .collect(Collectors.toList());
            case StoragePool:
                return storagePoolDao.listAll().stream()
                        .map(p -> p.getId())
                        .collect(Collectors.toList());
            default:
                return Collections.emptyList();
        }
    }

    // Root admin rules cover the whole cloud, domain admin rules their domain tree, other rules their own account.
    Pair<Long, List<Long>> getGenericRuleScope(ResourceAlertRule rule) {
        Account owner = accountDao.findById(rule.getAccountId());
        if (owner == null) {
            return null;
        }
        if (Account.Type.ADMIN.equals(owner.getType())) {
            return new Pair<>(null, null);
        }
        if (Account.Type.DOMAIN_ADMIN.equals(owner.getType()) || Account.Type.RESOURCE_DOMAIN_ADMIN.equals(owner.getType())) {
            return new Pair<>(null, domainDao.getDomainAndChildrenIds(owner.getDomainId()));
        }
        return new Pair<>(owner.getId(), null);
    }

    private Double getMetricValue(ResourceAlertRule.ResourceType type, ResourceAlertMetric metric, long resourceId) {
        if (!metric.appliesTo(type)) {
            return null;
        }
        switch (metric) {
            case CPU_UTILIZATION:
                if (type == ResourceAlertRule.ResourceType.VirtualMachine) {
                    VmStats s = getVmStats(resourceId);
                    return s != null ? s.getCPUUtilization() : null;
                }
                if (type == ResourceAlertRule.ResourceType.Host) {
                    HostStats s = statsCollector.getHostStats(resourceId);
                    return s != null ? s.getCpuUtilization() : null;
                }
                break;
            case MEMORY_UTILIZATION:
                if (type == ResourceAlertRule.ResourceType.VirtualMachine) {
                    VmStats s = getVmStats(resourceId);
                    if (s == null) return null;
                    double total = s.getMemoryKBs();
                    double free = s.getIntFreeMemoryKBs();
                    // free is -1 when VM has no balloon driver
                    if (total <= 0 || free < 0) return null;
                    return (1.0 - free / total) * 100.0;
                }
                if (type == ResourceAlertRule.ResourceType.Host) {
                    HostStats s = statsCollector.getHostStats(resourceId);
                    if (s == null) return null;
                    double total = s.getTotalMemoryKBs();
                    double free = s.getFreeMemoryKBs();
                    if (total <= 0) return null;
                    return ((total - free) / total) * 100.0;
                }
                break;
            case DISK_READ_IOPS: {
                VmStats s = getVmStats(resourceId);
                return s != null ? toVmRate(resourceId, s.getDiskReadIOs()) : null;
            }
            case DISK_WRITE_IOPS: {
                VmStats s = getVmStats(resourceId);
                return s != null ? toVmRate(resourceId, s.getDiskWriteIOs()) : null;
            }
            case DISK_READ_KBPS: {
                VmStats s = getVmStats(resourceId);
                return s != null ? toVmRate(resourceId, s.getDiskReadKBs()) : null;
            }
            case DISK_WRITE_KBPS: {
                VmStats s = getVmStats(resourceId);
                return s != null ? toVmRate(resourceId, s.getDiskWriteKBs()) : null;
            }
            case NETWORK_READ_KBPS: {
                if (type == ResourceAlertRule.ResourceType.Host) {
                    HostStats s = statsCollector.getHostStats(resourceId);
                    return s != null ? toHostNetworkRate(resourceId, "read", s.getNetworkReadKBs()) : null;
                }
                VmStats s = getVmStats(resourceId);
                return s != null ? toVmRate(resourceId, s.getNetworkReadKBs()) : null;
            }
            case NETWORK_WRITE_KBPS: {
                if (type == ResourceAlertRule.ResourceType.Host) {
                    HostStats s = statsCollector.getHostStats(resourceId);
                    return s != null ? toHostNetworkRate(resourceId, "write", s.getNetworkWriteKBs()) : null;
                }
                VmStats s = getVmStats(resourceId);
                return s != null ? toVmRate(resourceId, s.getNetworkWriteKBs()) : null;
            }
            case STORAGE_USED_IOPS: {
                // only reported by storage drivers that track IOPS
                StorageStats pool = statsCollector.getStoragePoolStats(resourceId);
                return pool != null && pool.getUsedIops() != null ? pool.getUsedIops().doubleValue() : null;
            }
            case VOLUME_USED_GB: {
                VolumeStats s = getVolumeStats(resourceId);
                return s != null ? s.getPhysicalSize() / (1024.0 * 1024.0 * 1024.0) : null;
            }
            case VOLUME_UTILIZATION: {
                VolumeStats s = getVolumeStats(resourceId);
                if (s == null || s.getVirtualSize() <= 0) return null;
                return ((double) s.getPhysicalSize() / s.getVirtualSize()) * 100.0;
            }
            case LOAD_AVERAGE: {
                HostStats s = statsCollector.getHostStats(resourceId);
                return s != null ? s.getLoadAverage() : null;
            }
            case STORAGE_UTILIZATION: {
                StorageStats pool = statsCollector.getStoragePoolStats(resourceId);
                if (pool == null || pool.getCapacityBytes() <= 0) return null;
                return ((double) pool.getByteUsed() / pool.getCapacityBytes()) * 100.0;
            }
            default:
                break;
        }
        return null;
    }

    // KVM reports VM disk and network as totals since its previous sample, other hypervisors as rates.
    Double toVmRate(long vmId, double value) {
        UserVmVO vm = userVmDao.findById(vmId);
        if (vm == null || !HypervisorType.KVM.equals(vm.getHypervisorType())) {
            return value;
        }
        Long sampleMillis = statsCollector.getRecentVmStatsSampleMillis(vmId);
        if (sampleMillis == null) {
            return null;
        }
        return value / (sampleMillis / 1000.0);
    }

    // KVM reports host network as a running total, so the rate is the change between two readings.
    Double toHostNetworkRate(long hostId, String direction, double totalKBs) {
        HostVO host = hostDao.findById(hostId);
        if (host == null || !HypervisorType.KVM.equals(host.getHypervisorType())) {
            return totalKBs;
        }
        String key = hostId + "." + direction;
        long now = currentTimeMillis();
        NetworkReading previous = hostNetworkReadings.get(key);
        if (previous != null && totalKBs == previous.totalKBs) {
            return previous.rate;
        }
        Double rate = null;
        if (previous != null && totalKBs > previous.totalKBs && now > previous.time) {
            rate = (totalKBs - previous.totalKBs) / ((now - previous.time) / 1000.0);
        }
        hostNetworkReadings.put(key, new NetworkReading(totalKBs, now, rate));
        return rate;
    }

    long currentTimeMillis() {
        return System.currentTimeMillis();
    }

    static final class NetworkReading {
        final double totalKBs;
        final long time;
        final Double rate;

        NetworkReading(double totalKBs, long time, Double rate) {
            this.totalKBs = totalKBs;
            this.time = time;
            this.rate = rate;
        }
    }

    // Stats are keyed by path, except OVA volumes which are keyed by chain info.
    private VolumeStats getVolumeStats(long volumeId) {
        VolumeVO vol = volumeDao.findById(volumeId);
        if (vol == null) return null;
        String locator = Storage.ImageFormat.OVA.equals(vol.getFormat()) ? vol.getChainInfo() : vol.getPath();
        return locator != null ? statsCollector.getVolumeStats(locator) : null;
    }

    // Alert times are stored without milliseconds and runs drift a little, so a cooldown equal to
    // the check interval would otherwise skip every other check.
    boolean canFire(long ruleId, Long resourceId, int resetInterval) {
        ResourceAlertVO last = alertDao.findLastFiredForRule(ruleId, resourceId);
        if (last == null) return true;
        long millisSinceLast = System.currentTimeMillis() - last.getAlertTimestamp().getTime();
        return millisSinceLast >= TimeUnit.SECONDS.toMillis(resetInterval) - COOLDOWN_TOLERANCE_MILLIS;
    }

    // The rule can be deleted or disabled while a run is in progress.
    boolean isStillActive(ResourceAlertRuleVO rule) {
        ResourceAlertRuleVO current = ruleDao.findById(rule.getId());
        return current != null && !ResourceAlertRule.State.Disabled.equals(current.getState());
    }

    private void fireAlert(ResourceAlertRuleVO rule, Long resourceId, double value) {
        if (!isStillActive(rule)) {
            return;
        }
        ResourceAlertVO alert = new ResourceAlertVO(
                rule.getId(), resourceId, rule.getMetric(), value, rule.getSeverity(),
                rule.getMessage(), new Date());
        alertDao.persist(alert);
        // A delete between the check above and the save would leave this alert behind and still send it.
        // Delete removes the rule before its history, so checking again after the save closes that gap.
        if (!isStillActive(rule)) {
            alertDao.remove(alert.getId());
            return;
        }

        Pair<String, String> resource = describeResource(rule.getResourceType(), resourceId);
        String subject = buildSubject(rule, resource);
        String body = buildBody(rule, resource, value);
        long dcId = getDataCenterId(rule.getResourceType(), resourceId);
        publishAlertEvent(dcId, subject, body);
        deliverToWebhooks(rule, alert, resource, value);

        if (rule.isEmail()) {
            sendEmail(subject, body);
        }

        logger.info("Alert fired: rule={} metric={} resource={} value={} threshold={}",
                rule.getUuid(), rule.getMetric(), resourceId, value, rule.getThreshold());
    }

    protected WebhookHelper getWebhookHelper() {
        try {
            return ComponentContext.getDelegateComponentOfType(WebhookHelper.class);
        } catch (NoSuchBeanDefinitionException e) {
            return null;
        }
    }

    private void deliverToWebhooks(ResourceAlertRuleVO rule, ResourceAlertVO alert, Pair<String, String> resource, double value) {
        List<Long> webhookIds = ruleWebhookDao.listWebhookIdsByRule(rule.getId());
        if (webhookIds.isEmpty()) {
            return;
        }
        WebhookHelper webhookHelper = getWebhookHelper();
        if (webhookHelper == null) {
            logger.warn("Unable to deliver alert for rule {} to webhooks as the webhook plugin is not enabled", rule.getUuid());
            return;
        }
        webhookHelper.deliverToWebhooks(webhookIds, rule.getAccountId(), ALERT_EVENT_TYPE,
                buildWebhookPayload(rule, alert, resource, value));
    }

    String buildWebhookPayload(ResourceAlertRuleVO rule, ResourceAlertVO alert, Pair<String, String> resource, double value) {
        JsonObject payload = new JsonObject();
        payload.addProperty("event", ALERT_EVENT_TYPE);
        payload.addProperty("id", alert.getUuid());
        payload.addProperty("ruleid", rule.getUuid());
        payload.addProperty("rulename", rule.getName());
        payload.addProperty("resourcetype", rule.getResourceType().name());
        payload.addProperty("resourceid", resource != null ? resource.first() : null);
        payload.addProperty("resourcename", resource != null ? resource.second() : null);
        payload.addProperty("metric", rule.getMetric());
        payload.addProperty("condition", rule.getCondition().name());
        payload.addProperty("threshold", rule.getThreshold());
        payload.addProperty("value", value);
        payload.addProperty("severity", rule.getSeverity().name());
        payload.addProperty("message", rule.getMessage());
        payload.addProperty("timestamp", alert.getAlertTimestamp().toInstant().toString());
        return payload.toString();
    }

    private Pair<String, String> describeResource(ResourceAlertRule.ResourceType type, Long id) {
        if (id == null) {
            return null;
        }
        switch (type) {
            case VirtualMachine: {
                UserVmVO vm = userVmDao.findByIdIncludingRemoved(id);
                return vm == null ? null : new Pair<>(vm.getUuid(),
                        StringUtils.isNotBlank(vm.getDisplayName()) ? vm.getDisplayName() : vm.getHostName());
            }
            case Volume: {
                VolumeVO volume = volumeDao.findByIdIncludingRemoved(id);
                return volume == null ? null : new Pair<>(volume.getUuid(), volume.getName());
            }
            case Host: {
                HostVO host = hostDao.findByIdIncludingRemoved(id);
                return host == null ? null : new Pair<>(host.getUuid(), host.getName());
            }
            case StoragePool: {
                StoragePoolVO pool = storagePoolDao.findByIdIncludingRemoved(id);
                return pool == null ? null : new Pair<>(pool.getUuid(), pool.getName());
            }
            default:
                return null;
        }
    }

    private String buildSubject(ResourceAlertRuleVO rule, Pair<String, String> resource) {
        return String.format("[%s] Resource Alert: %s %s %.2f on %s %s",
                rule.getSeverity().name(),
                rule.getMetric(),
                rule.getCondition().name(),
                rule.getThreshold(),
                rule.getResourceType().name(),
                resource != null ? StringUtils.defaultIfBlank(resource.second(), resource.first()) : "unknown");
    }

    private String buildBody(ResourceAlertRuleVO rule, Pair<String, String> resource, double value) {
        StringBuilder sb = new StringBuilder();
        sb.append("Rule: ").append(rule.getName()).append('\n');
        AccountVO owner = accountDao.findByIdIncludingRemoved(rule.getAccountId());
        if (owner != null) {
            sb.append("Account: ").append(owner.getAccountName()).append('\n');
        }
        DomainVO domain = domainDao.findByIdIncludingRemoved(rule.getDomainId());
        if (domain != null) {
            sb.append("Domain: ").append(domain.getPath()).append('\n');
        }
        sb.append("Resource Type: ").append(rule.getResourceType().name()).append('\n');
        if (resource != null) {
            sb.append("Resource: ").append(StringUtils.defaultString(resource.second())).append('\n');
            sb.append("Resource ID: ").append(resource.first()).append('\n');
        }
        sb.append("Metric: ").append(rule.getMetric()).append('\n');
        sb.append(String.format("Condition: %s %.2f%n", rule.getCondition().name(), rule.getThreshold()));
        sb.append(String.format("Current Value: %.2f%n", value));
        sb.append("Severity: ").append(rule.getSeverity().name()).append('\n');
        if (StringUtils.isNotBlank(rule.getMessage())) {
            sb.append("Message: ").append(rule.getMessage()).append('\n');
        }
        return sb.toString();
    }

    private long getDataCenterId(ResourceAlertRule.ResourceType type, long resourceId) {
        try {
            switch (type) {
                case VirtualMachine: {
                    UserVmVO vm = userVmDao.findById(resourceId);
                    return vm != null ? vm.getDataCenterId() : 0L;
                }
                case Volume: {
                    VolumeVO vol = volumeDao.findById(resourceId);
                    return vol != null ? vol.getDataCenterId() : 0L;
                }
                case Host: {
                    HostVO host = hostDao.findById(resourceId);
                    return host != null ? host.getDataCenterId() : 0L;
                }
                case StoragePool: {
                    StoragePoolVO pool = storagePoolDao.findById(resourceId);
                    return pool != null ? pool.getDataCenterId() : 0L;
                }
                default:
                    return 0L;
            }
        } catch (Exception e) {
            return 0L;
        }
    }

    private void sendEmail(String subject, String body) {
        if (mailSender == null || ArrayUtils.isEmpty(emailRecipients)) {
            return;
        }
        SMTPMailProperties mailProps = new SMTPMailProperties();
        if (StringUtils.isNotBlank(senderAddress)) {
            mailProps.setSender(new MailAddress(senderAddress));
        }
        mailProps.setSubject(subject);
        mailProps.setContent(body);
        mailProps.setContentType("text/plain");

        Set<MailAddress> addresses = new HashSet<>();
        for (String recipient : emailRecipients) {
            if (StringUtils.isNotBlank(recipient)) {
                addresses.add(new MailAddress(recipient.trim()));
            }
        }
        mailProps.setRecipients(addresses);
        emailExecutor.execute(() -> mailSender.sendMail(mailProps));
    }

    // package-private so tests can stub it without needing a Spring context
    void publishAlertEvent(long dcId, String subject, String body) {
        try {
            AlertGenerator.publishAlertOnEventBus(ALERT_EVENT_TYPE, dcId, null, subject, body);
        } catch (Exception e) {
            logger.warn("Failed to publish resource alert on the event bus", e);
        }
    }

    @Override
    public String getConfigComponentName() {
        return ResourceAlertManagerImpl.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[]{EVAL_INTERVAL, RULES_PER_ACCOUNT_LIMIT, DEFAULT_RESET_INTERVAL, HISTORY_RETENTION_DAYS};
    }
}
