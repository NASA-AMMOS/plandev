import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import ampcsParser, { extractRootElementName } from './ampcs-parser.js';

const here = dirname(fileURLToPath(import.meta.url));
const cdictDir = resolve(here, '../../../cdict');
const commandXml = readFileSync(resolve(cdictDir, 'command_banananation.xml'), 'utf-8');
const telemetryXml = readFileSync(resolve(cdictDir, 'channel_banananation.xml'), 'utf-8');
const parameterXml = readFileSync(resolve(cdictDir, 'parameter_banananation.xml'), 'utf-8');

describe('extractRootElementName', () => {
  it('resolves standard LF XML with declaration for command_dictionary', () => {
    expect(extractRootElementName(commandXml)).toBe('command_dictionary');
  });
  it('resolves standard LF XML with declaration for telemetry_dictionary', () => {
    expect(extractRootElementName(telemetryXml)).toBe('telemetry_dictionary');
  });
  it('resolves standard LF XML with declaration for param-def', () => {
    expect(extractRootElementName(parameterXml)).toBe('param-def');
  });
  it('resolves Windows CRLF line endings', () => {
    expect(extractRootElementName(commandXml.replace(/\n/g, '\r\n'))).toBe('command_dictionary');
  });
  it('resolves single-line prolog followed immediately by the root tag', () => {
    expect(extractRootElementName('<?xml version="1.0"?><command_dictionary></command_dictionary>')).toBe(
      'command_dictionary',
    );
  });
  it('resolves XML without a declaration', () => {
    expect(extractRootElementName('<param-def></param-def>')).toBe('param-def');
  });
  it('skips leading blank lines and whitespace', () => {
    expect(extractRootElementName('\n\n   \n<command_dictionary/>')).toBe('command_dictionary');
  });
  it('skips a UTF-8 BOM', () => {
    expect(extractRootElementName('\uFEFF<?xml version="1.0"?>\n<telemetry_dictionary/>')).toBe('telemetry_dictionary');
  });
  it('skips a leading XML comment before the root', () => {
    expect(extractRootElementName('<!-- authored by X -->\n<command_dictionary/>')).toBe('command_dictionary');
  });
  it('ignores attributes on the root element', () => {
    expect(extractRootElementName('<?xml version="1.0"?><command_dictionary xmlns="urn:x" version="1"/>')).toBe(
      'command_dictionary',
    );
  });
  it('skips a DOCTYPE declaration with an internal subset', () => {
    expect(extractRootElementName('<!DOCTYPE foo [ <!ELEMENT bar EMPTY> ]>\n<param-def/>')).toBe('param-def');
  });
  it('returns null for an empty string', () => {
    expect(extractRootElementName('')).toBeNull();
  });
  it('returns null when no root element follows the prolog', () => {
    expect(extractRootElementName('<?xml version="1.0"?>')).toBeNull();
  });
  it('does not read inside a comment when choosing the root', () => {
    expect(extractRootElementName('<!--<command_dictionary>-->\n<unknown_root/>')).toBe('unknown_root');
  });
});

describe('parseDictionary', () => {
  it('parses a standard LF command dictionary', () => {
    expect(ampcsParser.parseDictionary(commandXml).commandDictionary).toBeDefined();
  });
  it('parses a CRLF command dictionary', () => {
    const crlf = commandXml.replace(/\n/g, '\r\n');
    expect(ampcsParser.parseDictionary(crlf).commandDictionary).toBeDefined();
  });
  it('parses a telemetry dictionary', () => {
    expect(ampcsParser.parseDictionary(telemetryXml).channelDictionary).toBeDefined();
  });
  it('parses a parameter dictionary', () => {
    expect(ampcsParser.parseDictionary(parameterXml).parameterDictionary).toBeDefined();
  });
  it('throws on an unsupported root element', () => {
    expect(() => ampcsParser.parseDictionary('<?xml version="1.0"?>\n<unknown_root/>')).toThrow(
      'POST /dictionary: Unsupported dictionary',
    );
  });
  it('throws on empty input', () => {
    expect(() => ampcsParser.parseDictionary('')).toThrow('POST /dictionary: Unsupported dictionary');
  });
  it('throws when a comment mentions <command_dictionary> but the real root is unsupported', () => {
    expect(() => ampcsParser.parseDictionary('<!--<command_dictionary>-->\n<unknown_root/>')).toThrow(
      'POST /dictionary: Unsupported dictionary',
    );
  });
});
