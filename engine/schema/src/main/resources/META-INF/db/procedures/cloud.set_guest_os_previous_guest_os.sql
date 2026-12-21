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

-- Drop the procedure `SET_GUEST_OS_PREVIOUS_GUEST_OS` if it already exists.
DROP PROCEDURE IF EXISTS `cloud`.`SET_GUEST_OS_PREVIOUS_GUEST_OS`;

-- Create the procedure `SET_GUEST_OS_PREVIOUS_GUEST_OS` to set the previous guest OS used as fallback
-- by a guest OS (guest_os.previous_guest_os_id). Only sets the link when it is not set yet.
CREATE PROCEDURE `cloud`.`SET_GUEST_OS_PREVIOUS_GUEST_OS` (
    IN guest_os_display_name VARCHAR(255),
    IN previous_guest_os_display_name VARCHAR(255)
        )
BEGIN
UPDATE `cloud`.`guest_os` g
    SET g.previous_guest_os_id = (SELECT p.id FROM (SELECT id, display_name FROM `cloud`.`guest_os` WHERE removed IS NULL) p
                                  WHERE p.display_name = previous_guest_os_display_name LIMIT 1)
    WHERE g.display_name = guest_os_display_name
      AND g.previous_guest_os_id IS NULL
      AND g.removed IS NULL
      AND EXISTS (SELECT 1 FROM (SELECT id, display_name FROM `cloud`.`guest_os` WHERE removed IS NULL) p
                  WHERE p.display_name = previous_guest_os_display_name);
END;
