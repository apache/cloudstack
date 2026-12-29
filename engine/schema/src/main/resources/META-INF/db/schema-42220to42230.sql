-- Licensed to the Apache Software Foundation (ASF) under one
-- or more contributor license agreements.  See the NOTICE file
-- distributed with this work for additional information
-- regarding copyright ownership.  The ASF licenses this file
-- to you under the Apache License, Version 2.0 (the
-- "License"); you may not use this file except in compliance
-- with the License.  You may obtain a copy of the License at
--
--   http://www.apache.org/licenses/LICENSE-2.0
--
-- Unless required by applicable law or agreed to in writing,
-- software distributed under the License is distributed on an
-- "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
-- KIND, either express or implied.  See the License for the
-- specific language governing permissions and limitations
-- under the License.

--;
-- Schema upgrade from 4.22.2.0 to 4.22.3.0
--;

--- Set the image format of volumes created on a specified storage pool that were left without one
UPDATE `cloud`.`volumes` v
JOIN `cloud`.`storage_pool` sp ON sp.id = v.pool_id
LEFT JOIN `cloud`.`cluster` c ON c.id = sp.cluster_id
SET v.format = CASE
    WHEN sp.pool_type = 'RBD' THEN 'RAW'
    WHEN COALESCE(c.hypervisor_type, sp.hypervisor) = 'XenServer' THEN 'VHD'
    WHEN COALESCE(c.hypervisor_type, sp.hypervisor) = 'KVM' THEN 'QCOW2'
    WHEN COALESCE(c.hypervisor_type, sp.hypervisor) = 'VMware' THEN 'OVA'
END
WHERE v.format IS NULL AND v.removed IS NULL AND v.state = 'Ready' AND v.volume_type = 'DATADISK'
  AND (sp.pool_type = 'RBD' OR COALESCE(c.hypervisor_type, sp.hypervisor) IN ('XenServer', 'KVM', 'VMware'));
