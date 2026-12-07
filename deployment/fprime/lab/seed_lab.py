#!/usr/bin/env python3
"""
Seed the "F Prime Sequencing Lab" workspace: two Cargo projects scaffolded by the toolchain, the lab's
sequences and tests, a plan-generated Rust sequence, and real builds through the F Prime Actions.
Every outcome is checked: valid sequences build and verify, the intended failures fail for the
intended reason and write nothing, tests run and pass, one output is fresh and one deliberately stale.
Exits 1 when any check fails. Standard library only.

Run setup.py with --name "F Prime Sequencing Lab" first (adaptation, parcel, workspace, Actions).

The plan-generated example needs the banananation model JAR (built by `./gradlew assemble` at
examples/banananation/build/libs/banananation.jar, or --banananation-jar). It uploads the model
once, creates a plan with one BakeBananaBread activity, simulates it, adds the template
seqdev/examples/BakeBananaBread.rs.hbs and expands it. Without the JAR that example is reported as
missing and everything else is seeded.

Reruns never overwrite user work: lab files are written only when missing (files that differ from
the lab's are reported, not replaced), and an Action runs only for an output that is missing or an
expected failure / test that has not been demonstrated yet. `--restore-examples` puts the lab's own
files back (each overwrite is a normal save, so earlier content stays in the file's history); it
deletes nothing and does not rebuild.

  python3 deployment/fprime/lab/seed_lab.py --gateway http://localhost:9000 --hasura http://localhost:8080 \\
      --workspace http://localhost:28000 --action http://localhost:27186
"""
import argparse
import hashlib
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
FILES = os.path.join(HERE, 'files')
REPO = os.path.abspath(os.path.join(HERE, '..', '..', '..'))
NAME = 'F Prime Sequencing Lab'
ACTIONS = ('F Prime compile', 'F Prime new sequence', 'F Prime test')
# Built and verified on first seed; the first of each project is the one its scaffold creates.
RUST_BUILDS = ['restricted_checkout', 'recommended_math', 'unrestricted_sweep', 'factor_campaign']
STALE = 'recommended_math'  # built, then edited: its output is deliberately out of date
HELPERS_MOD = '\n/// Steps shared by this project\'s sequences (src/helpers.rs).\npub mod helpers;\n'
PLAN_SOURCE = 'rust/src/bin/bake_bread_from_plan.rs'
SEQ_ID = 'bake_bread'
MODEL = ('F Prime Lab banananation', '1')
PLAN_NAME = 'F Prime Lab plan'
TEMPLATE_NAME = 'F Prime Lab BakeBananaBread (Rust)'


def sha(data):
    return hashlib.sha256(data if isinstance(data, bytes) else data.encode()).hexdigest()


class Lab:
    def __init__(self, args):
        self.a = args
        self.failures = []
        self.missing_examples = []
        self.token = self.json('POST', f'{args.gateway}/auth/login', {'username': args.username, 'password': args.password})['token']
        rows = self.gql('query($n:String!){ workspace(where:{name:{_eq:$n}}){ id parcel_id } }', {'n': NAME})['workspace']
        if not rows:
            sys.exit(f'No workspace "{NAME}": run setup.py --name "{NAME}" first.')
        if len(rows) > 1:
            sys.exit(f'{len(rows)} workspaces are named "{NAME}" ({[r["id"] for r in rows]}); rename the extra ones.')
        self.ws, self.parcel_id = rows[0]['id'], rows[0]['parcel_id']
        defs = self.gql('query($w:Int!){ action_definition(where:{workspace_id:{_eq:$w}}){ id name settings } }', {'w': self.ws})
        self.actions = {d['name']: d for d in defs['action_definition']}
        absent = [a for a in ACTIONS if a not in self.actions]
        if absent:
            sys.exit(f'Workspace {self.ws} lacks the Actions {absent}: run setup.py --name "{NAME}" first.')

    # --- HTTP ---------------------------------------------------------------------------------------
    def request(self, method, url, body=None, headers=None):
        h = {'Authorization': f'Bearer {getattr(self, "token", "")}', 'x-hasura-role': self.a.role, **(headers or {})}
        try:
            with urllib.request.urlopen(urllib.request.Request(url, body, h, method=method)) as r:
                return r.read()
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return None
            raise SystemExit(f'{method} {url}: HTTP {e.code} {e.read().decode()[:500]}')
        except urllib.error.URLError as e:
            raise SystemExit(f'{url}: {e.reason}. Is the PlanDev stack running, and are the service URLs right?')

    def json(self, method, url, payload):
        return json.loads(self.request(method, url, json.dumps(payload).encode(), {'Content-Type': 'application/json'}))

    def gql(self, query, variables=None):
        result = self.json('POST', f'{self.a.hasura}/v1/graphql', {'query': query, 'variables': variables or {}})
        if 'errors' in result:
            raise SystemExit(json.dumps(result['errors'])[:2000])
        return result['data']

    def url(self, path, kind='ws'):
        return f'{self.a.workspace}/{kind}/{self.ws}/' + '/'.join(urllib.parse.quote(p) for p in path.split('/'))

    def read(self, path):
        return self.request('GET', self.url(path))

    def metadata(self, path):
        data = self.request('GET', self.url(path, 'metadata'))
        return json.loads(data) if data else None

    def put(self, path, data):
        boundary = uuid.uuid4().hex
        body = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{os.path.basename(path)}"\r\n'
                f'Content-Type: application/octet-stream\r\n\r\n').encode() + data + f'\r\n--{boundary}--\r\n'.encode()
        self.request('PUT', self.url(path) + '?type=file&overwrite=true', body,
                     {'Content-Type': f'multipart/form-data; boundary={boundary}'})

    def ensure(self, path, data):
        """Writes a lab file when it is missing (or differs, with --restore-examples). Returns whether it wrote."""
        data = data if isinstance(data, bytes) else data.encode()
        current = self.read(path)
        if current == data:
            return False
        if current is not None and not self.a.restore_examples:
            print(f'  kept {path} (differs from the lab example; --restore-examples puts it back)')
            return False
        self.put(path, data)
        print(f'  {"restored" if current is not None else "wrote"} {path}')
        return True

    # --- Actions ------------------------------------------------------------------------------------
    def run(self, action, parameters):
        """Runs an Action as the UI does (insert the run, then send the user's token) and waits for it."""
        definition = self.actions[action]
        run_id = self.gql('mutation($r:action_run_insert_input!){ insert_action_run_one(object:$r){ id } }', {'r': {
            'action_definition_id': definition['id'], 'has_secrets': True,
            'parameters': parameters, 'settings': definition['settings']}})['insert_action_run_one']['id']
        self.json('POST', f'{self.a.action}/secrets', {'action_run_id': run_id, 'secrets': {}})
        for _ in range(900):
            run = self.gql('query($id:Int!){ action_run_by_pk(id:$id){ id status results error } }', {'id': run_id})['action_run_by_pk']
            if run['status'] in ('success', 'failed', 'cancelled'):
                print(f'  {action} {json.dumps(parameters)} -> run {run_id}: {run["status"]}')
                return run
            time.sleep(1)
        raise SystemExit(f'run {run_id} did not finish')

    def previous_run(self, action, source):
        runs = self.gql('query($id:Int!){ action_run(where:{action_definition_id:{_eq:$id}}, order_by:{id:desc}){ id parameters status results error } }',
                        {'id': self.actions[action]['id']})['action_run']
        return next((r for r in runs if f'"{source}"' in json.dumps(r['parameters'])), None)

    def check(self, ok, message):
        print(f'  {"ok  " if ok else "FAIL"} {message}')
        if not ok:
            self.failures.append(message)

    # --- Outcomes -----------------------------------------------------------------------------------
    def provenance(self, artifact):
        user = (self.metadata(artifact) or {}).get('user') or {}
        return user.get('build') or user.get('fprimeBuild')

    def freshness(self, artifact):
        """(source unchanged, other inputs unchanged) as the editor reports it, from the saved files."""
        p = self.provenance(artifact)
        source = self.read(p['source'])
        own = next(i for i in p['inputs'] if p['source'] == i['path'] or p['source'].endswith('/' + i['path']))
        folder = p['source'][:len(p['source']) - len(own['path'])]
        others = [i for i in p['inputs'] if i is not own and i['sha256'] != (p.get('dictionary') or {}).get('sha256')]
        inputs_ok = all((data := self.read(folder + i['path'])) is not None and sha(data) == i['sha256'] for i in others)
        return source is not None and sha(source) == p['sourceSha256'], inputs_ok

    def check_built(self, source, artifact, rust):
        data = self.read(artifact)
        p = self.provenance(artifact) if data is not None else None
        self.check(data is not None and p is not None and p['source'] == source and p['sha256'] == sha(data),
                   f'{artifact} exists with provenance naming {source} and matching its bytes')
        if rust and p:
            self.check((p.get('verify') or {}).get('ok') is True, f'{artifact} passed verify')

    def build(self, source, artifact, rust=True):
        """Compiles when the output is missing (first seed); checks the result either way."""
        if self.read(artifact) is None:
            if self.read(source) is None:
                self.check(False, f'{source} exists to build')
                return
            run = self.run('F Prime compile', {'source': {'path': source}})
            self.check(run['status'] == 'success', f'{source} builds (run {run["id"]})')
        self.check_built(source, artifact, rust)

    def expect_failure(self, source, stage, phrase, artifact):
        """The build must fail at `stage` with `phrase` in a diagnostic, writing nothing. An earlier run is
        reused when it shows that; otherwise (none, or from an older toolchain or Action) it builds again."""
        def errors(run):
            diagnostics = ((run.get('results') or {}).get('data') or {}).get('diagnostics') or []
            return [d for d in diagnostics if d.get('severity') == 'error']

        def failed_as_expected(run):
            e = errors(run)
            return run['status'] == 'failed' and e and all(d.get('stage') == stage for d in e) and any(phrase in d.get('message', '') for d in e)

        run = self.previous_run('F Prime compile', source)
        if not run or not failed_as_expected(run):
            run = self.run('F Prime compile', {'source': {'path': source}})
        ok, found = failed_as_expected(run), errors(run)
        self.check(ok,
                   f'{source} fails at the {stage} stage ("{phrase}") in run {run["id"]}: '
                   + ('; '.join(f'{d.get("stage")}: {d.get("message")}' for d in found[:3]) or f'status {run["status"]} {run.get("error")}'))
        self.check(self.read(artifact) is None, f'no {artifact} was written')

    # --- The plan-generated example ------------------------------------------------------------------
    def wait(self, what, fetch, done, seconds=600):
        for _ in range(seconds):
            value = fetch()
            if done(value):
                return value
            time.sleep(1)
        raise SystemExit(f'{what} did not finish in {seconds} s')

    def plan_example(self):
        """Model, plan, simulation, template and expansion for SEQ_ID; returns the simulation dataset id."""
        jar = self.a.banananation_jar
        rows = self.gql('query($n:String!,$v:String!){ mission_model(where:{name:{_eq:$n},version:{_eq:$v}}){ id } }',
                        {'n': MODEL[0], 'v': MODEL[1]})['mission_model']
        if rows:
            model_id = rows[0]['id']
        elif not os.path.exists(jar):
            return None
        else:
            boundary = uuid.uuid4().hex
            body = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="banananation.jar"\r\n'
                    'Content-Type: application/java-archive\r\n\r\n').encode() + open(jar, 'rb').read() + f'\r\n--{boundary}--\r\n'.encode()
            jar_id = json.loads(self.request('POST', f'{self.a.gateway}/file', body,
                                             {'Content-Type': f'multipart/form-data; boundary={boundary}'}))['id']
            model_id = self.gql('mutation($m:mission_model_insert_input!){ insert_mission_model_one(object:$m){ id } }',
                                {'m': {'name': MODEL[0], 'version': MODEL[1], 'mission': 'fprime-lab', 'definition_file_id': jar_id}})['insert_mission_model_one']['id']
            print(f'  model {model_id} uploaded')
        self.wait('model processing', lambda: self.gql(
            'query($m:Int!){ activity_type(where:{model_id:{_eq:$m}, name:{_eq:"BakeBananaBread"}}){ name } }', {'m': model_id})['activity_type'],
            bool)

        plans = self.gql('query($n:String!,$m:Int!){ plan(where:{name:{_eq:$n},model_id:{_eq:$m}}){ id } }',
                         {'n': PLAN_NAME, 'm': model_id})['plan']
        if plans:
            plan_id = plans[0]['id']
        else:
            plan_id = self.gql('mutation($p:plan_insert_input!){ insert_plan_one(object:$p){ id } }', {'p': {
                'model_id': model_id, 'name': PLAN_NAME, 'start_time': '2026-12-01T00:00:00+00:00', 'duration': '24:00:00'}})['insert_plan_one']['id']
            self.gql('mutation($a:activity_directive_insert_input!){ insert_activity_directive_one(object:$a){ id } }', {'a': {
                'plan_id': plan_id, 'type': 'BakeBananaBread', 'name': 'Bake bread', 'start_offset': '01:00:00',
                'arguments': {'temperature': 350.0, 'tbSugar': 2, 'glutenFree': True}}})
            print(f'  plan {plan_id} created')

        result = self.gql('query($p:Int!){ simulate(planId:$p, force:false){ simulationDatasetId status reason } }', {'p': plan_id})['simulate']
        dataset_id = result['simulationDatasetId']
        dataset = self.wait('simulation', lambda: self.gql(
            'query($d:Int!){ simulation_dataset_by_pk(id:$d){ status dataset_id } }', {'d': dataset_id})['simulation_dataset_by_pk'],
            lambda d: d['status'] in ('success', 'failed', 'incomplete'))
        if dataset['status'] != 'success':
            self.check(False, f'plan {plan_id} simulates (dataset {dataset_id}: {dataset["status"]})')
            return None

        templates = self.gql('query($n:String!){ sequence_template(where:{name:{_eq:$n}}){ id } }', {'n': TEMPLATE_NAME})['sequence_template']
        if not templates:
            definition = open(os.path.join(HERE, '..', 'seqdev', 'examples', 'BakeBananaBread.rs.hbs')).read()
            added = self.gql('''mutation($n:String!,$m:Int!,$p:Int!,$t:String!){ addTemplate(name:$n, modelId:$m, parcelId:$p,
                templateDefinition:$t, activityTypeName:"BakeBananaBread", language:"text"){ id errors { message } } }''',
                             {'n': TEMPLATE_NAME, 'm': model_id, 'p': self.parcel_id, 't': definition})['addTemplate']
            if added.get('errors'):
                raise SystemExit(f'addTemplate: {added["errors"]}')
        spans = self.gql('query($d:Int!){ span(where:{dataset_id:{_eq:$d}, type:{_eq:"BakeBananaBread"}}){ span_id } }',
                         {'d': dataset['dataset_id']})['span']
        self.gql('''mutation($s:sequence_insert_input!){ insert_sequence_one(object:$s,
            on_conflict:{constraint:sequence_primary_key, update_columns:[]}){ seq_id } }''',
                 {'s': {'seq_id': SEQ_ID, 'simulation_dataset_id': dataset_id, 'metadata': {}}})
        for span in spans:
            self.gql('''mutation($i:sequence_to_simulated_activity_insert_input!){ insert_sequence_to_simulated_activity_one(object:$i,
                on_conflict:{constraint:sequence_to_simulated_activity_primary_key, update_columns:[seq_id]}){ seq_id } }''',
                     {'i': {'seq_id': SEQ_ID, 'simulation_dataset_id': dataset_id, 'simulated_activity_id': span['span_id']}})
        expanded = self.gql('mutation($s:[String!]!,$d:Int!,$m:Int!){ expandAllTemplates(seqIds:$s, simulationDatasetId:$d, modelId:$m){ success } }',
                            {'s': [SEQ_ID], 'd': dataset_id, 'm': model_id})['expandAllTemplates']
        self.check(expanded['success'], f'template expansion of {SEQ_ID} for simulation dataset {dataset_id}')
        return dataset_id

    def plan_generated(self):
        """Writes the latest expansion of SEQ_ID with the provenance Send to workspace records. Returns whether the source exists."""
        if self.read(PLAN_SOURCE) is not None:
            return True
        dataset = self.plan_example()
        if dataset is None:
            self.missing_examples.append(
                f'{PLAN_SOURCE}: no banananation model JAR at {self.a.banananation_jar} (run ./gradlew assemble, or pass '
                '--banananation-jar), so the plan-generated example and its plan ↔ sequence navigation are not seeded')
            return False
        data = self.gql('''query($s:String!,$d:Int!){
            expanded_templates(where:{seq_id:{_eq:$s}, simulation_dataset_id:{_eq:$d}}, order_by:{id:desc}, limit:1){ id created_at expanded_template }
            sequence_to_simulated_activity(where:{seq_id:{_eq:$s}, simulation_dataset_id:{_eq:$d}}, order_by:{simulated_activity_id:asc}){ simulated_activity_id }
            simulation_dataset_by_pk(id:$d){ simulation { plan { id name start_time duration model_id } } } }''',
                        {'s': SEQ_ID, 'd': dataset})
        if not data['expanded_templates']:
            self.check(False, f'an expansion of {SEQ_ID} exists for simulation dataset {dataset}')
            return False
        expansion, plan = data['expanded_templates'][0], data['simulation_dataset_by_pk']['simulation']['plan']
        self.put(PLAN_SOURCE, expansion['expanded_template'].encode())
        print(f'  wrote {PLAN_SOURCE} (expansion {expansion["id"]} of plan {plan["id"]})')
        user = {
            'generatedFrom': {
                'expandedAt': expansion['created_at'], 'expandedTemplateId': expansion['id'],
                'kind': 'sequence-template-expansion', 'planId': plan['id'], 'planName': plan['name'], 'seqId': SEQ_ID,
                'simulationDatasetId': dataset,
                'spanIds': [r['simulated_activity_id'] for r in data['sequence_to_simulated_activity']],
                'writtenAt': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
            },
            'model': {'id': plan['model_id']},
            'plan': {'derivationGroups': [], 'duration': plan['duration'], 'name': plan['name'], 'start': plan['start_time']},
            'sequence_metadata': {}, 'simulation_dataset_id': dataset,
        }
        self.request('POST', self.url(PLAN_SOURCE, 'metadata'), json.dumps({'user': user}).encode(), {'Content-Type': 'application/json'})
        return True

    # --- Seeding ------------------------------------------------------------------------------------
    def scaffold(self, project, sequence, profile):
        """Creates the project with its first sequence; returns that sequence's path when it was created now."""
        if self.read(f'{project}/Cargo.toml') is not None:
            return None
        print(f'scaffolding {project}/ ({sequence}, {profile})')
        run = self.run('F Prime new sequence', {'profile': profile, 'project': project, 'sequence': sequence, 'test': False})
        self.check(run['status'] == 'success', f'{project}/ scaffolded (run {run["id"]})')
        return f'{project}/src/bin/{sequence}.rs'

    def seed(self):
        print(f'workspace {self.ws}: {NAME}')
        # The scaffold writes a starter for its first sequence; the lab's version replaces it right away.
        scaffolded = {self.scaffold('rust', 'restricted_checkout', 'restrict'),
                      self.scaffold('failing', 'profile_violation', 'recommended')}

        print('files')
        stale_source = f'rust/src/bin/{STALE}.rs'
        first_seed = self.read(f'rust/out/{STALE}.wasm') is None and self.read(stale_source) is None
        for root, _, names in os.walk(FILES):
            for name in sorted(names):
                rel = os.path.relpath(os.path.join(root, name), FILES)
                if rel == stale_source or name.endswith('.built.rs'):
                    continue  # written around its build, below
                data = open(os.path.join(root, name), 'rb').read()
                if rel in scaffolded:
                    self.put(rel, data)
                    print(f'  wrote {rel} (over the scaffold\'s starter)')
                    continue
                wrote = self.ensure(rel, data)
                if wrote and rel == 'rust/src/helpers.rs':
                    lib = self.read('rust/src/lib.rs').decode()
                    if 'pub mod helpers;' not in lib:
                        self.put('rust/src/lib.rs', (lib.rstrip('\n') + '\n' + HELPERS_MOD).encode())
                        print('  added `pub mod helpers;` to rust/src/lib.rs')
        plan_source = self.plan_generated()

        print('builds')
        if first_seed:
            # The stale-build example: build the original, then save the edit.
            self.put(stale_source, open(os.path.join(FILES, 'rust/src/bin/recommended_math.built.rs'), 'rb').read())
            self.build(stale_source, f'rust/out/{STALE}.wasm')
            self.put(stale_source, open(os.path.join(FILES, stale_source), 'rb').read())
        elif self.a.restore_examples:
            self.ensure(stale_source, open(os.path.join(FILES, stale_source), 'rb').read())
        for name in [n for n in RUST_BUILDS if not (first_seed and n == STALE)] + (['bake_bread_from_plan'] if plan_source else []):
            self.build(f'rust/src/bin/{name}.rs', f'rust/out/{name}.wasm')
        self.build('sequences/startup.seq', 'sequences/startup.bin', rust=False)

        # Checked when this run set them up; afterwards users edit and rebuild, so it is only reported.
        print('freshness' + ('' if first_seed else ' (reported only: the lab was seeded before)'))
        report = self.check if first_seed else lambda ok, message: print(f'  {"yes " if ok else "no  "} {message}')
        if self.read('rust/out/restricted_checkout.wasm') is not None:
            source_ok, inputs_ok = self.freshness('rust/out/restricted_checkout.wasm')
            report(source_ok and inputs_ok, 'rust/out/restricted_checkout.wasm is fresh (source and every input unchanged)')
        if self.read(f'rust/out/{STALE}.wasm') is not None:
            source_ok, inputs_ok = self.freshness(f'rust/out/{STALE}.wasm')
            report(not source_ok and inputs_ok, f'rust/out/{STALE}.wasm is stale: its source changed since the build, nothing else did')

        print('expected failures')
        self.expect_failure('failing/src/bin/profile_violation.rs', 'profile', 'loops are not allowed',
                            'failing/out/profile_violation.wasm')
        self.expect_failure('sequences/invalid.seq', 'dictionary', '', 'sequences/invalid.bin')

        print('tests')
        run = self.previous_run('F Prime test', 'rust/tests/behavior.rs') or self.run('F Prime test', {'source': 'rust/tests/behavior.rs'})
        data = (run.get('results') or {}).get('data') or {}
        self.check(run['status'] == 'success' and data.get('outcome') == 'passed' and (data.get('executed') or 0) > 0,
                   f'behaviour tests ran and passed (run {run["id"]}: {data.get("executed")} executed, outcome {data.get("outcome")})')

        print()
        for missing in self.missing_examples:
            print(f'MISSING {missing}')
        if self.failures:
            print(f'{len(self.failures)} check(s) failed:')
            for f in self.failures:
                print(f'  - {f}')
            sys.exit(1)
        print(f'Sequencing Lab ready: workspace {self.ws} ("{NAME}").')


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('--gateway', default='http://localhost:9000')
    p.add_argument('--hasura', default='http://localhost:8080')
    p.add_argument('--workspace', default='http://localhost:28000')
    p.add_argument('--action', default='http://localhost:27186', help='action server URL')
    p.add_argument('--username', default=os.environ.get('PLANDEV_USERNAME', 'test'))
    p.add_argument('--password', default=os.environ.get('PLANDEV_PASSWORD', 'test'))
    p.add_argument('--role', default='aerie_admin')
    p.add_argument('--banananation-jar', default=os.path.join(REPO, 'examples', 'banananation', 'build', 'libs', 'banananation.jar'))
    p.add_argument('--restore-examples', action='store_true',
                   help="put the lab's own files back where they differ (saved as new versions; deletes nothing)")
    Lab(p.parse_args()).seed()


if __name__ == '__main__':
    main()
