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

import { h } from 'vue'
import { Input, Modal } from 'ant-design-vue'
import { i18n } from '@/locales'

let pendingPrompt = null

/**
 * Asks the user for a 2FA code. Requests made while the prompt is open share its result.
 * @returns {Promise<string|null>} the code, or null if the user cancels
 */
export function promptTwoFactorCode (errorText) {
  if (!pendingPrompt) {
    pendingPrompt = new Promise(resolve => {
      let code = ''
      const modal = Modal.confirm({
        title: i18n.global.t('label.2FA'),
        content: () => h('div', [
          h('p', errorText || i18n.global.t('message.two.factor.code.required')),
          h(Input, {
            autofocus: true,
            autocomplete: 'one-time-code',
            placeholder: i18n.global.t('label.enter.code'),
            onChange: e => { code = e.target.value.trim() },
            onPressEnter: () => {
              if (code) {
                modal.destroy()
                resolve(code)
              }
            }
          })
        ]),
        okText: i18n.global.t('label.ok'),
        cancelText: i18n.global.t('label.cancel'),
        // Returning a rejected promise keeps the dialog open
        onOk: () => code ? resolve(code) : Promise.reject(new Error('empty code')),
        onCancel: () => resolve(null)
      })
    }).finally(() => { pendingPrompt = null })
  }
  return pendingPrompt
}
