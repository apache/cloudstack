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
package com.cloud.ha;

/**
 * What the investigators and then the fencers say about an instance on one host.
 */
enum HostCheck {
    /** The host does not run the instance, or the instance was fenced off. */
    SAFE_TO_STOP,
    /** The host runs the instance. */
    ALIVE,
    /** No investigator knows whether the host runs the instance, and no fencer could fence it off. */
    UNKNOWN
}
