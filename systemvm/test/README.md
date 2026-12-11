<!--
 Licensed to the Apache Software Foundation (ASF) under one
 or more contributor license agreements.  See the NOTICE file
 distributed with this work for additional information
 regarding copyright ownership.  The ASF licenses this file
 to you under the Apache License, Version 2.0 (the
 "License"); you may not use this file except in compliance
 with the License.  You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

 Unless required by applicable law or agreed to in writing,
 software distributed under the License is distributed on an
 "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 KIND, either express or implied.  See the License for the
 specific language governing permissions and limitations
 under the License.
-->

# System VM unit tests

Offline unit tests for the Python that runs inside the System VMs. Nothing here
needs a running VM, a hypervisor or a network.

`__init__.py` puts `systemvm/debian/opt/cloud/bin` on `sys.path`, so the `cs`
package and `configure` import from here without further setup.

## The `test_*.py` files (pytest)

```sh
python3 -m venv venv
./venv/bin/pip install pytest netaddr
./venv/bin/python -m pytest systemvm/test/ -v
```

`.gitignore` already excludes `venv/`.

`netaddr` is required by the `cs/` rule engine. It is installed in the System VM
image by `tools/appliance/systemvmtemplate/scripts/install_systemvm_packages.sh`,
but it is not declared in `requirements.txt` (which is marvin-only), so the
virtualenv above installs it explicitly.

`test_cs_address_rules.py` drives `CsIP.post_configure` and
`CsForwardingRules.processStaticNatRule` with in-memory databags and a recording
fake in place of `CsHelper.execute`, then asserts the emitted
`(table, position, rule)` triples. It pins:

- the static NAT rule stream: the `PREROUTING-ethN-def` mark chain, `MARK` plus
  `CONNMARK --save-mark`, and device-scoped SNAT;
- the `#6144` / `#6153` `RETURN` rules for private-gateway networks and static
  routes inside the static-NAT chain;
- `CsAddress` per-NIC behaviour: `CONNMARK --set-xmark` on new inbound
  connections, `restore-mark` on guest interfaces, and the fwmark `ip rule` per
  interface table;
- the `#13942` defect: source NAT must not rewrite traffic the router itself
  originates on a secondary public interface, while still translating forwarded
  guest traffic.

## The `Test*.py` files (nose/unittest)

These predate the pytest files and are run by `runtests.sh`, which needs `nose`.
They are not collected by `pytest`: pytest's default patterns are `test_*.py` and
`*_test.py`, and these are named `Test*.py`.

On Python 3.12 `runtests.sh` does not currently run: `nose` imports the `imp`
module, removed in 3.12, and `mock` is not a declared dependency. Migrating them
is a separate change; the `test_*.py` files above are unaffected and are what the
pytest invocation runs.

## Linting

The `flake8` hook in `.pre-commit-config.yaml` uses `.github/linters/.flake8`,
whose `select` list is deliberately narrow and does not include `F401`. An unused
import therefore passes pre-commit; `python -m pyflakes` catches it.
