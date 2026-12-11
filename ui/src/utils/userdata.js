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

// Parses the userdata details string returned by the API ("{K1=v1, K2=v2}") into an object
export function parseUserDataDetails (details) {
  const result = {}
  if (!details) {
    return result
  }
  let content = details.trim()
  if (content.startsWith('{') && content.endsWith('}')) {
    content = content.substring(1, content.length - 1)
  }
  for (const pair of content.split(', ')) {
    const idx = pair.indexOf('=')
    if (idx > 0) {
      result[pair.substring(0, idx).trim()] = pair.substring(idx + 1)
    }
  }
  return result
}
