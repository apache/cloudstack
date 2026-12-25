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

-- Log context ids (logid:…, ctx-…, job-…) of the thread that recorded each event, so its log lines can be found
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.event', 'context_ids', 'varchar(1024) DEFAULT NULL COMMENT "comma-separated log context ids of the thread that recorded the event"');
