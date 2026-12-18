# -- coding: utf-8 --
# Licensed to the Apache Software Foundation (ASF) under one
# or more contributor license agreements.  See the NOTICE file
# distributed with this work for additional information
# regarding copyright ownership.  The ASF licenses this file
# to you under the Apache License, Version 2.0 (the
# "License"); you may not use this file except in compliance
# with the License.  You may obtain a copy of the License at
#
# http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing,
# software distributed under the License is distributed on an
# "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
# KIND, either express or implied.  See the License for the
# specific language governing permissions and limitations
# under the License.
"""
The router's netfilter ruleset, built in full on every run and loaded with one
"nft -f" transaction, so that packets never see a partly built ruleset.

IPv4 rules for NAT'd networks are collected in config.get_fw() as
[table, position, chain, rule] entries, rule being an nft rule statement.
The tables and chains are those the router had under iptables. Position is
"" to append, "front" to insert at the top, "top" to insert at the top and
drop the rule from where it already was, a number to insert at that position
(ACL chains: ahead of the chain's last rule), "delete" to remove an earlier
rule, "policy" to set a base chain's policy (rule is the policy).
A rule of None only creates the chain.

The NETWORK_STATS and VPN_STATS counters live in their own table, as named
counters, so that reloading the other tables keeps the traffic totals the
network usage scripts read.
"""
from collections import OrderedDict
import logging
import os
import re
import subprocess

from .CsDatabag import CsCmdLine

RULES_FILE = "/etc/iptables/rules.nftables"
OLD_IPTABLES_FILES = ["/etc/iptables/rules.v4", "/etc/iptables/rules.v6"]
STATS_TABLE = "vr_stats"
STATS_CHAINS = ("NETWORK_STATS", "VPN_STATS")

# The tables iptables-nft creates. They are removed in the transaction that
# loads ours, which converts a router running older scripts in place.
IPTABLES_TABLES = [(family, name) for family in ("ip", "ip6")
                   for name in ("filter", "nat", "mangle", "raw", "security")]

# iptables table -> our table and its built-in chains (type, hook, priority)
BUILTIN = OrderedDict([
    ("filter", ("vr_filter", {"INPUT": ("filter", "input", 0),
                              "FORWARD": ("filter", "forward", 0),
                              "OUTPUT": ("filter", "output", 0)})),
    ("nat", ("vr_nat", {"PREROUTING": ("nat", "prerouting", -100),
                        "INPUT": ("nat", "input", 100),
                        "OUTPUT": ("nat", "output", -100),
                        "POSTROUTING": ("nat", "postrouting", 100)})),
    ("mangle", ("vr_mangle", {"PREROUTING": ("filter", "prerouting", -150),
                              "INPUT": ("filter", "input", -150),
                              "FORWARD": ("filter", "forward", -150),
                              "OUTPUT": ("route", "output", -150),
                              "POSTROUTING": ("filter", "postrouting", -150)})),
    # "ct helper set" needs the conntrack entry (priority -200) and has to see
    # the public address before DNAT (-100)
    ("raw", ("vr_raw", {"PREROUTING": ("filter", "prerouting", -160)})),
])

OWNED_TABLES = [("ip", t[0]) for t in BUILTIN.values()] + [("ip", STATS_TABLE)] + \
    [("ip", "ip4_firewall"), ("ip", "ip4_acl"), ("ip6", "ip6_firewall"), ("ip6", "ip6_acl")]


def base_rules(router_type, control=None):
    """ The rules every router of this type keeps once configured; control
    names the interface for SSH when it differs from the usual one """
    ct_in = 'iifname "%s" ct state related,established accept'
    ssh = 'iifname "%s" tcp dport 3922 ct state new,established accept'
    if router_type == "vpcrouter":
        return [
            ["filter", "", "INPUT", "ip daddr 224.0.0.18 accept"],
            ["filter", "", "INPUT", "ip daddr 225.0.0.50 accept"],
            ["filter", "", "INPUT", "ip protocol icmp accept"],
            ["filter", "", "INPUT", 'iifname "lo" accept'],
            ["filter", "", "INPUT", ssh % (control or "eth0")],
            ["filter", "", "INPUT", "ct state related,established accept"],
            ["filter", "", "FORWARD", "ct state related,established accept"],
        ]
    if router_type == "ilbvm":
        return [
            ["filter", "", "INPUT", ct_in % "eth0"],
            ["filter", "", "INPUT", ct_in % "eth1"],
            ["filter", "", "INPUT", "ip protocol icmp accept"],
            ["filter", "", "INPUT", 'iifname "lo" accept'],
            ["filter", "", "INPUT", 'iifname "%s" tcp dport 3922 ct state new accept' % (control or "eth1")],
        ]
    rules = [
        ["filter", "", "INPUT", "ip daddr 224.0.0.18 accept"],
        ["filter", "", "INPUT", "ip daddr 225.0.0.50 accept"],
        ["filter", "", "INPUT", ct_in % "eth0"],
        ["filter", "", "INPUT", ct_in % "eth1"],
        ["filter", "", "INPUT", ct_in % "eth2"],
        ["filter", "", "INPUT", "ip protocol icmp accept"],
        ["filter", "", "INPUT", 'iifname "lo" accept'],
        ["filter", "", "INPUT", 'iifname "eth0" udp dport 67 accept'],
        ["filter", "", "INPUT", ssh % (control or "eth1")],
    ]
    if router_type != "dhcpsrvr":
        rules.append(["filter", "", "INPUT", 'iifname "eth0" tcp dport 80 ct state new accept'])
    rules += [
        ["filter", "", "FORWARD", 'iifname "eth0" oifname "eth1" ct state related,established accept'],
        ["filter", "", "FORWARD", 'iifname "eth2" oifname "eth0" ct state related,established accept'],
        ["filter", "", "FORWARD", 'iifname "eth0" oifname "eth0" ct state new accept'],
        ["filter", "", "FORWARD", 'iifname "eth0" oifname "eth0" ct state related,established accept'],
        ["filter", "", "FORWARD", 'iifname "eth0" oifname "eth2" jump FW_OUTBOUND'],
        ["filter", "", "FW_EGRESS_RULES", None],
        ["filter", "", "FW_OUTBOUND", "ct state related,established accept"],
        ["filter", "", "FW_OUTBOUND", "jump FW_EGRESS_RULES"],
        ["mangle", "", "PREROUTING", "ct state related,established meta mark set ct mark"],
    ]
    return rules


def ipv4_tables(base_entries, entries, sets):
    """ Replay the entries as iptables would have run them on a fresh router """
    tables = OrderedDict()

    def chain(table, name):
        if table not in tables:
            tables[table] = NftTable("ip", BUILTIN[table][0])
        c = tables[table].chain(name)
        builtin = BUILTIN[table][1]
        if name in builtin and c.base is None:
            c.base = builtin[name]
        return c

    for name in ("INPUT", "FORWARD", "OUTPUT"):
        chain("filter", name).policy = "accept" if name == "OUTPUT" else "drop"

    base = set()
    for table, _, name, rule in base_entries:
        c = chain(table, name)
        if rule is not None:
            c.rules.append(rule)
            base.add((table, name, rule))

    done = set()
    for entry in entries:
        table, position, name, rule = entry
        table = table or "filter"
        key = (table, str(position), name, rule)
        if key in done:
            continue
        done.add(key)
        if position == "policy":
            chain(table, name).policy = rule
            continue
        c = chain(table, name)
        if rule is None:
            continue
        if position == "delete":
            if rule in c.rules:
                c.rules.remove(rule)
            continue
        if rule.startswith("jump ") or rule.startswith("goto "):
            chain(table, rule.split()[1])
        if not isinstance(position, int) and (table, name, rule) in base:
            continue
        if position == "top":
            c.rules = [r for r in c.rules if r != rule]
            c.rules.insert(0, rule)
        elif position == "front":
            c.rules.insert(0, rule)
        elif isinstance(position, int):
            if name.startswith("ACL_INBOUND") or name.startswith("ACL_OUTBOUND"):
                # ahead of the chain's last rule (its DROP or RETURN)
                c.rules.insert(max(len(c.rules) - 1, 0), rule)
            elif position - 1 <= len(c.rules):
                c.rules.insert(position - 1, rule)
            else:
                logging.error("Cannot insert rule at %s in chain %s: %s", position, name, rule)
        else:
            c.rules.append(rule)

    if "filter" in tables:
        filter_table = tables["filter"]
        for name, cidrs in sets.items():
            filter_table.declarations.append(
                "set %s { type ipv4_addr; flags interval; auto-merge; %s}" %
                (name, "elements = { %s } " % ", ".join(cidrs) if cidrs else ""))
    if "raw" in tables:
        tables["raw"].declarations.append('ct helper ftp { type "ftp" protocol tcp; }')
    return tables


def transaction(replaced, desired):
    """ nft input that removes the replaced tables and loads the desired ones """
    lines = []
    for family, name in replaced:
        lines.append("table %s %s {}" % (family, name))
        if (family, name) == ("ip", STATS_TABLE) and (family, name) in desired:
            # flushed, not deleted: the named counters keep their totals
            lines.append("flush table %s %s" % (family, name))
        else:
            lines.append("delete table %s %s" % (family, name))
    for table_lines in desired.values():
        lines += table_lines
    return "\n".join(lines) + "\n"


def checksum_fill(router_type):
    """ Fill in the checksum of DHCP replies, which older DHCP clients check. nft has
    no such action, so this one rule stays in iptables, in the ip mangle table that
    every load replaces """
    chains = ["POSTROUTING", "OUTPUT"] if router_type == "vpcrouter" else ["POSTROUTING"]
    for chain in chains:
        try:
            result = subprocess.run(["iptables", "-t", "mangle", "-A", chain, "-p", "udp", "-m", "udp", "--dport", "68",
                                     "-j", "CHECKSUM", "--checksum-fill"], stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
        except OSError as e:
            logging.error("Cannot add the DHCP checksum rule: %s", e)
            return
        if result.returncode != 0:
            logging.error("Cannot add the DHCP checksum rule to %s: %s", chain, result.stderr.decode().strip())


def boot_ruleset(router_type, control):
    """ The IPv4 rules a router starts with, until its configuration arrives """
    tables = ipv4_tables(base_rules(router_type, control), [], {})
    desired = OrderedDict(((t.family, t.name), t.render()) for t in tables.values())
    replaced = IPTABLES_TABLES + [("ip", t[0]) for t in BUILTIN.values()] + [("ip", STATS_TABLE)]
    return transaction(replaced, desired)


class NftChain(object):

    def __init__(self, name):
        self.name = name
        self.base = None
        self.policy = None
        self.rules = []

    def unique_rules(self):
        """ A rule repeated further down can never decide anything: keep the first """
        seen = set()
        rules = []
        for rule in self.rules:
            if rule not in seen:
                seen.add(rule)
                rules.append(rule)
        return rules

    def render(self, rules=None):
        lines = ["\tchain %s {" % self.name]
        if self.base:
            line = "\t\ttype %s hook %s priority %d;" % self.base
            if self.policy:
                line += " policy %s;" % self.policy
            lines.append(line)
        for rule in self.unique_rules() if rules is None else rules:
            lines.append("\t\t%s" % rule)
        lines.append("\t}")
        return lines


class NftTable(object):

    def __init__(self, family, name):
        self.family = family
        self.name = name
        self.chains = OrderedDict()
        self.declarations = []

    def chain(self, name):
        if name not in self.chains:
            self.chains[name] = NftChain(name)
        return self.chains[name]

    def has_chain(self, name):
        return name in self.chains

    def render(self, skip_chains=(), skip_rule=None):
        lines = ["table %s %s {" % (self.family, self.name)]
        lines += ["\t%s" % d for d in self.declarations]
        for chain in self.chains.values():
            if chain.name in skip_chains:
                continue
            rules = [r for r in chain.unique_rules() if not (skip_rule and skip_rule(r))]
            lines += chain.render(rules)
        lines.append("}")
        return lines


class CsNetfilters(object):
    """ Builds and loads the whole ruleset """

    def __init__(self, config):
        self.config = config

    def build_ipv4(self):
        return ipv4_tables(base_rules(CsCmdLine("cmdline").get_type()), self.config.get_fw(), self.config.get_nft_sets())

    def build_stats(self, tables):
        """ The counters the NETWORK_STATS and VPN_STATS chains held, attached where those chains were jumped to """
        stats = NftTable("ip", STATS_TABLE)
        for table_name, table in tables.items():
            builtin = BUILTIN[table_name][1]
            for chain in table.chains.values():
                if chain.name not in builtin:
                    continue
                for rule in chain.unique_rules():
                    target = rule.split()[1] if rule.startswith("jump ") else None
                    if not target or not target.startswith(STATS_CHAINS) or target not in table.chains:
                        continue
                    hook = builtin[chain.name][1]
                    hook_chain = stats.chain(hook.upper())
                    hook_chain.base = ("filter", hook, -1)
                    hook_chain.policy = "accept"
                    for index, match in enumerate(table.chains[target].unique_rules(), 1):
                        counter = "%s__%d" % (target, index)
                        if 'counter %s {}' % counter not in stats.declarations:
                            stats.declarations.append('counter %s {}' % counter)
                        hook_chain.rules.append('%s counter name "%s"' % (match, counter))
        return stats

    def build_nft(self, family, name, default_chains, entries, icmp_rule, ct_hooks):
        """ Replay the nft entries (routed IPv4, IPv6) as the "nft add" commands that loaded them before """
        if len(entries) == 0:
            return None
        table = NftTable(family, name)

        def add_chain(chain_name, hook, action):
            chain = table.chain(chain_name)
            if hook:
                chain.base = ("filter", hook, 0)
                if action:
                    chain.policy = action
            if hook in ("input", "output"):
                chain.rules.append(icmp_rule)
            if hook in ct_hooks:
                chain.rules.append("ct state established,related accept")

        for chain_name, hook, action in default_chains:
            add_chain(chain_name, hook, action)
        for fw in entries:
            chain_name = fw['chain']
            rule = fw.get('rule')
            if fw['type'] == "chain":
                hook = ""
                if "output" in chain_name:
                    hook = "output"
                elif "input" in chain_name:
                    hook = "input"
                add_chain(chain_name, hook, rule)
                continue
            jump = re.search(r"\b(?:jump|goto) (\S+)", rule)
            if not table.has_chain(chain_name) or (jump and not table.has_chain(jump.group(1))):
                logging.error("Skipping rule for a chain that does not exist: table=%s chain=%s rule=%s", name, chain_name, rule)
                continue
            logging.info("Add: rule=%s in address_family=%s table=%s, chain=%s", rule, family, name, chain_name)
            table.chain(chain_name).rules.append(rule)
        return table

    def build(self):
        """ The nft transaction that replaces every table the router owns """
        desired = OrderedDict()
        if not self.config.is_routed():
            v4 = self.build_ipv4()
            stats = self.build_stats(v4)
            stats_chains = set()
            for table in v4.values():
                stats_chains.update(c for c in table.chains if c.startswith(STATS_CHAINS))
            for table in v4.values():
                desired[(table.family, table.name)] = table.render(
                    skip_chains=stats_chains,
                    skip_rule=lambda r: r.startswith("jump ") and r.split()[1] in stats_chains)
            if stats.chains:
                desired[("ip", STATS_TABLE)] = stats.render()
        else:
            raw = self.build_ipv4().get("raw")
            if raw:
                desired[("ip", raw.name)] = raw.render()

        ip4_defaults = [("INPUT", "input", "drop"), ("FORWARD", "forward", "accept"), ("OUTPUT", "output", "accept")]
        icmp4 = "icmp type { echo-request, echo-reply } accept"
        icmp6 = "icmpv6 type { echo-request, echo-reply, nd-neighbor-solicit, nd-router-advert, nd-neighbor-advert } accept"
        for table in [
                self.build_nft("ip", "ip4_firewall", ip4_defaults, self.config.get_nft_ipv4_fw(), icmp4, ("forward",)),
                self.build_nft("ip", "ip4_acl", ip4_defaults, self.config.get_nft_ipv4_acl(), icmp4, ("forward",)),
                self.build_nft("ip6", "ip6_acl", [("acl_input", "input", "drop"), ("acl_forward", "forward", "accept")],
                               self.config.get_ipv6_acl(), icmp6, ("input", "forward")),
                self.build_nft("ip6", "ip6_firewall", [("fw_input", "input", "drop"), ("fw_forward", "forward", "accept")],
                               self.config.get_ipv6_fw(), icmp6, ("input", "forward"))]:
            if table:
                desired[(table.family, table.name)] = table.render()

        return transaction(IPTABLES_TABLES + OWNED_TABLES, desired)

    def apply(self):
        ruleset = self.build()
        # each pass drops one line, so this ends
        while True:
            error = self.load(ruleset)
            if error is None:
                break
            line = self.failed_rule_line(ruleset, error)
            if line is None:
                raise Exception("Failed to load the nftables ruleset: %s" % error)
            # A rule nft rejects is left out, as a failed iptables command used to be
            lines = ruleset.split("\n")
            logging.error("Leaving out a rule nft rejects: %s (%s)", lines[line - 1].strip(), error.strip())
            ruleset = "\n".join(lines[:line - 1] + lines[line:])

        if not self.config.is_routed():
            checksum_fill(CsCmdLine("cmdline").get_type())
        with open(RULES_FILE, "w") as f:
            f.write(ruleset)
        for path in OLD_IPTABLES_FILES:
            if os.path.exists(path):
                os.remove(path)
        self.destroy_ipsets()

    @staticmethod
    def load(ruleset):
        proc = subprocess.run(["nft", "-f", "-"], input=ruleset.encode(), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        if proc.returncode == 0:
            return None
        return proc.stderr.decode()

    @staticmethod
    def failed_rule_line(ruleset, error):
        """ The line of the rule nft rejected, if it is a rule inside a chain """
        match = re.search(r"^/dev/stdin:(\d+):", error, re.MULTILINE)
        if not match:
            return None
        line = int(match.group(1))
        lines = ruleset.split("\n")
        if line < 1 or line > len(lines) or not lines[line - 1].startswith("\t\t") or \
                lines[line - 1].strip().startswith("type "):
            return None
        return line

    @staticmethod
    def destroy_ipsets():
        """ Remove the ipsets of older scripts; nothing references them once the iptables tables are gone """
        try:
            names = subprocess.run(["ipset", "list", "-n"], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL).stdout
        except OSError:
            return
        if names.strip():
            subprocess.run(["ipset", "destroy"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


if __name__ == "__main__":
    # python3 -m cs.CsNetfilter <router type> <SSH interface>: load the boot rules
    import sys
    error = CsNetfilters.load(boot_ruleset(sys.argv[1], sys.argv[2]))
    if error:
        sys.exit("Failed to load the boot firewall: %s" % error)
    checksum_fill(sys.argv[1])
