#!/usr/bin/env python3
"""
Install F Prime sequencing into a running PlanDev: dictionary, SeqDev adaptation, the F Prime
Actions, a parcel and a workspace with example sequences. Standard library only.

Safe to rerun: what is already installed and unchanged is left alone. The adaptation is updated and
an Action gets a new version only when its bundle changed; example files are written only when
missing (never over a user's edits); Action settings are kept. An existing dictionary of the same
mission and version is reused unless --update-dictionary is given. A parcel on another command
dictionary or adaptation, or a workspace on another parcel, stops the run with an explanation
(--update re-points the parcel); other channel/parameter dictionaries in the parcel are kept.

  python3 deployment/fprime/setup.py \\
      --gateway http://localhost:9000 --hasura http://localhost:8080 --workspace http://localhost:28000 \\
      --dictionary sequencing-server/plugins/fprime-dictionary-parser/test/dictionary/MathDeploymentTopologyDictionary.json

Build the bundles first (cd deployment/fprime/seqdev && npm ci && npm run build). See README.md.
"""
import argparse
import hashlib
import json
import os
import sys
import urllib.error
import urllib.request
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
ACTIONS = {
    'F Prime compile': ('fprime-compile.js', '.seq → .bin (fprime-seqgen), .rs → .wasm (fprime-wasm build + verify)'),
    'F Prime new sequence': ('fprime-new-sequence.js', 'New Rust/WASM sequence (and Cargo project) from fprime-wasm scaffolding'),
    'F Prime test': ('fprime-test.js', 'Run a Rust/WASM project\'s behaviour tests (fprime-wasm test)'),
    'F Prime project check': ('fprime-project-check.js',
                              'Preview (then apply) managed-file marks, [[bin]] cleanup and dictionary sync for an existing project'),
    'F Prime verify': ('fprime-verify.js', 'Check an existing .wasm (any revision) against sequencer.toml limits, without rebuilding'),
    'F Prime view WAT': ('fprime-wat.js', 'Show an existing .wasm (any revision) as WebAssembly text, read-only'),
}


class Client:
    def __init__(self, args):
        self.args = args
        self.token = self.post_json(f'{args.gateway}/auth/login',
                                    {'username': args.username, 'password': args.password})['token']

    def request(self, url, body=None, headers=None, method=None, ok=()):
        """`ok`: HTTP error codes returned as None instead of stopping the run."""
        headers = {'Authorization': f'Bearer {getattr(self, "token", "")}', 'x-hasura-role': self.args.role, **(headers or {})}
        try:
            return urllib.request.urlopen(urllib.request.Request(url, body, headers, method=method)).read()
        except urllib.error.HTTPError as e:
            if e.code in ok:
                return None
            raise SystemExit(f'{method or ("POST" if body else "GET")} {url}: HTTP {e.code} {e.read().decode()[:500]}')
        except urllib.error.URLError as e:
            raise SystemExit(f'{url}: {e.reason}. Is the PlanDev stack running, and are the service URLs right?')

    def post_json(self, url, payload):
        return json.loads(self.request(url, json.dumps(payload).encode(), {'Content-Type': 'application/json'}))

    def gql(self, query, variables=None):
        result = self.post_json(f'{self.args.hasura}/v1/graphql', {'query': query, 'variables': variables or {}})
        if 'errors' in result:
            raise SystemExit(json.dumps(result['errors'])[:2000])
        return result['data']

    def upload(self, url, name, data, method='POST', ok=()):
        boundary = uuid.uuid4().hex
        body = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{name}"\r\n'
                f'Content-Type: application/octet-stream\r\n\r\n').encode() + data + f'\r\n--{boundary}--\r\n'.encode()
        return self.request(url, body, {'Content-Type': f'multipart/form-data; boundary={boundary}'}, method, ok)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('--gateway', default='http://localhost:9000')
    p.add_argument('--hasura', default='http://localhost:8080')
    p.add_argument('--workspace', default='http://localhost:28000', help='workspace service URL')
    p.add_argument('--username', default=os.environ.get('PLANDEV_USERNAME', 'test'))
    p.add_argument('--password', default=os.environ.get('PLANDEV_PASSWORD', 'test'))
    p.add_argument('--role', default='aerie_admin')
    p.add_argument('--dictionary', required=True, help='F Prime JSON dictionary (e.g. <deployment>TopologyDictionary.json)')
    p.add_argument('--name', default='F Prime', help='name of the adaptation, parcel and workspace')
    p.add_argument('--toolchain-url', default=None,
                   help='build endpoint as the action server reaches it (default http://fprime_toolchain:9258; '
                        'an existing Action keeps its setting unless this is given)')
    p.add_argument('--update-dictionary', action='store_true',
                   help='re-upload the dictionary even when one with this mission and version exists (updated in place)')
    p.add_argument('--update', action='store_true',
                   help='re-point an existing parcel of this name at this dictionary and adaptation')
    args = p.parse_args()
    dist = os.path.join(HERE, 'seqdev', 'dist')
    if not os.path.exists(os.path.join(dist, 'adaptation.js')):
        sys.exit('Build the bundles first: cd deployment/fprime/seqdev && npm ci && npm run build')
    c = Client(args)

    # Dictionary: persisted, so Actions can compile against the exact file the editor parsed.
    dictionary = open(args.dictionary).read()
    metadata = json.loads(dictionary)['metadata']
    mission, version = metadata['deploymentName'], metadata['projectVersion']
    lookup = '''query($m:String!,$v:String!){
        command_dictionary(where:{mission:{_eq:$m},version:{_eq:$v}}){ id updated_at }
        channel_dictionary(where:{mission:{_eq:$m},version:{_eq:$v}}){ id }
        parameter_dictionary(where:{mission:{_eq:$m},version:{_eq:$v}}){ id } }'''
    ids = c.gql(lookup, {'m': mission, 'v': version})
    if ids['command_dictionary'] and not args.update_dictionary:
        print(f'dictionary: {mission} {version} already uploaded ({ids["command_dictionary"][0]["updated_at"]}), reused; '
              'pass --update-dictionary to replace it with this file')
    else:
        # Re-uploading the same mission/version updates it in place (re-parsed by the current parser).
        c.gql('mutation($d:String!){ uploadDictionary(dictionary:$d, persistDictionaryToFilesystem:true){ command } }',
              {'d': dictionary})
        ids = c.gql(lookup, {'m': mission, 'v': version})
        print(f'dictionary: {mission} {version} uploaded')
    command_id = ids['command_dictionary'][0]['id']
    channel_id = (ids['channel_dictionary'] or [{}])[0].get('id')
    parameter_ids = sorted(d['id'] for d in ids['parameter_dictionary'])
    print(f'  command dictionary {command_id}')

    # Adaptation: updated only when the bundle differs (an update reloads it in every open editor).
    code = open(os.path.join(dist, 'adaptation.js')).read()
    rows = c.gql('query($n:String!){ sequence_adaptation(where:{name:{_eq:$n}}){ id adaptation } }', {'n': args.name})['sequence_adaptation']
    if rows:
        adaptation_id = rows[0]['id']
        if rows[0]['adaptation'] != code:
            c.gql('mutation($id:Int!,$a:String!){ update_sequence_adaptation_by_pk(pk_columns:{id:$id}, _set:{adaptation:$a}){ id } }',
                  {'id': adaptation_id, 'a': code})
            print(f'adaptation: {adaptation_id} updated ({len(code)} bytes)')
        else:
            print(f'adaptation: {adaptation_id} unchanged')
    else:
        adaptation_id = c.gql('mutation($n:String!,$a:String!){ insert_sequence_adaptation_one(object:{name:$n, adaptation:$a}){ id } }',
                              {'n': args.name, 'a': code})['insert_sequence_adaptation_one']['id']
        print(f'adaptation: {adaptation_id} created')

    # Parcel.
    rows = c.gql('''query($n:String!){ parcel(where:{name:{_eq:$n}}){ id command_dictionary_id channel_dictionary_id
        sequence_adaptation_id parameter_dictionaries { parameter_dictionary_id } } }''', {'n': args.name})['parcel']
    parcel = {'command_dictionary_id': command_id, 'channel_dictionary_id': channel_id, 'sequence_adaptation_id': adaptation_id}
    if rows:
        parcel_id = rows[0]['id']
        current = {k: rows[0][k] for k in parcel}
        current_parameters = sorted(p['parameter_dictionary_id'] for p in rows[0]['parameter_dictionaries'])
        if current == parcel and current_parameters == parameter_ids:
            print(f'parcel: {parcel_id} unchanged')
        elif not args.update and all(current[k] == parcel[k] for k in ('command_dictionary_id', 'sequence_adaptation_id')):
            # Builds and editors check against the command dictionary and adaptation; other dictionaries are the user's.
            print(f'parcel: {parcel_id} kept (its channel/parameter dictionaries differ from this upload; --update replaces them)')
        elif not args.update:
            sys.exit(f'parcel "{args.name}" ({parcel_id}) uses another command dictionary or adaptation '
                     f'({current}, parameter dictionaries {current_parameters}). Nothing was changed; rerun with --update '
                     'to re-point it (editors and builds in its workspaces then use this dictionary), or use --name.')
        else:
            c.gql('mutation($id:Int!,$p:parcel_set_input!){ update_parcel_by_pk(pk_columns:{id:$id}, _set:$p){ id } }',
                  {'id': parcel_id, 'p': parcel})
            c.gql('mutation($id:Int!){ delete_parcel_to_parameter_dictionary(where:{parcel_id:{_eq:$id}}){ affected_rows } }', {'id': parcel_id})
            if parameter_ids:
                c.gql('mutation($o:[parcel_to_parameter_dictionary_insert_input!]!){ insert_parcel_to_parameter_dictionary(objects:$o){ affected_rows } }',
                      {'o': [{'parcel_id': parcel_id, 'parameter_dictionary_id': i} for i in parameter_ids]})
            print(f'parcel: {parcel_id} re-pointed')
    else:
        parcel_id = c.gql('mutation($p:parcel_insert_input!){ insert_parcel_one(object:$p){ id } }',
                          {'p': {**parcel, 'name': args.name}})['insert_parcel_one']['id']
        if parameter_ids:
            c.gql('mutation($o:[parcel_to_parameter_dictionary_insert_input!]!){ insert_parcel_to_parameter_dictionary(objects:$o){ affected_rows } }',
                  {'o': [{'parcel_id': parcel_id, 'parameter_dictionary_id': i} for i in parameter_ids]})
        print(f'parcel: {parcel_id} created')

    # Workspace with the example sequences (written only when missing: never over a user's edits).
    rows = c.gql('query($n:String!){ workspace(where:{name:{_eq:$n}}){ id parcel_id } }', {'n': args.name})['workspace']
    if len(rows) > 1:
        sys.exit(f'{len(rows)} workspaces are named "{args.name}" ({[r["id"] for r in rows]}); rename one or use --name.')
    if rows:
        workspace_id = rows[0]['id']
        if rows[0]['parcel_id'] != parcel_id:
            sys.exit(f'workspace "{args.name}" ({workspace_id}) uses parcel {rows[0]["parcel_id"]}, not {parcel_id}; '
                     'change it in Workspace Settings or use --name.')
        print(f'workspace: {workspace_id} exists')
    else:
        created = c.post_json(f'{args.workspace}/ws/create',
                              {'parcelId': parcel_id, 'workspaceLocation': args.name.lower().replace(' ', '-'),
                               'workspaceName': args.name})
        workspace_id = created if isinstance(created, int) else created.get('id', created.get('workspaceId'))
        print(f'workspace: {workspace_id} created')
    for name in ('startup.seq', 'invalid.seq'):
        written = c.upload(f'{args.workspace}/ws/{workspace_id}/sequences/{name}?type=file', name,
                           open(os.path.join(HERE, 'seqdev', 'examples', name), 'rb').read(), 'PUT', ok=(409,))
        print(f'  sequences/{name}: {"written" if written is not None else "exists, kept"}')

    # Actions, defined in the workspace. A new version only when the bundle changed: the stored file
    # name starts with the bundle's content hash. Existing settings are kept.
    for name, (bundle, description) in ACTIONS.items():
        data = open(os.path.join(dist, bundle), 'rb').read()
        stem = f'{bundle[:-3]}-{hashlib.sha256(data).hexdigest()[:12]}'
        rows = c.gql('''query($n:String!,$w:Int!){ action_definition(where:{name:{_eq:$n},workspace_id:{_eq:$w}}){ id settings
            versions(order_by:{revision:desc}, limit:1){ revision action_file { name } } } }''',
                     {'n': name, 'w': workspace_id})['action_definition']
        latest = rows[0]['versions'][0] if rows and rows[0]['versions'] else None
        if latest and latest['action_file']['name'].startswith(stem):
            action_id, state = rows[0]['id'], f'unchanged (version {latest["revision"]})'
        else:
            file_id = json.loads(c.upload(f'{args.gateway}/file', f'{stem}.js', data))['id']
            if rows:
                action_id = rows[0]['id']
                revision = c.gql('mutation($v:action_definition_version_insert_input!){ insert_action_definition_version_one(object:$v){ revision } }',
                                 {'v': {'action_definition_id': action_id, 'action_file_id': file_id}})['insert_action_definition_version_one']['revision']
                state = f'new version {revision}'
            else:
                action_id = c.gql('mutation($a:action_definition_insert_input!){ insert_action_definition_one(object:$a){ id } }',
                                  {'a': {'name': name, 'description': description, 'workspace_id': workspace_id,
                                         'versions': {'data': [{'action_file_id': file_id}]}}})['insert_action_definition_one']['id']
                state = 'created'
        settings = dict((rows[0]['settings'] or {}) if rows else {})
        if args.toolchain_url or 'toolchainUrl' not in settings:
            settings['toolchainUrl'] = args.toolchain_url or 'http://fprime_toolchain:9258'
            c.gql('mutation($id:Int!,$s:jsonb!){ update_action_definition_by_pk(pk_columns:{id:$id}, _set:{settings:$s}){ id } }',
                  {'id': action_id, 's': settings})
        print(f'action: {name} ({action_id}) {state}')
    print(f'\nDone. Workspace "{args.name}" is workspace {workspace_id}: <SeqDev URL>/workspaces/{workspace_id}')


if __name__ == '__main__':
    main()
