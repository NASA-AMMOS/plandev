import type { ChannelDictionary, CommandDictionary, ParameterDictionary } from '@nasa-jpl/plandev-ampcs';
import * as ampcs from '@nasa-jpl/plandev-ampcs';

export enum DictionaryHeaders {
  'command_dictionary' = 'command_dictionary',
  'parameter_dictionary' = 'param-def',
  'channel_dictionary' = 'telemetry_dictionary',
}

// Extract the root element name from an XML string, skipping any UTF-8 BOM,
// leading whitespace, XML declaration, processing instructions, comments, and
// DOCTYPE (including an internal subset). Returns null if no root element
// can be found. This avoids the previous reliance on fixed line positions,
// which broke on CRLF, single-line prologs, comments, BOM, and attributes.
export function extractRootElementName(xml: string): string | null {
  let s = xml.charCodeAt(0) === 0xfeff ? xml.slice(1) : xml;
  while (s.length > 0) {
    s = s.replace(/^\s+/, '');
    if (s.startsWith('<?')) {
      const end = s.indexOf('?>');
      if (end < 0) return null;
      s = s.slice(end + 2);
    } else if (s.startsWith('<!--')) {
      const end = s.indexOf('-->');
      if (end < 0) return null;
      s = s.slice(end + 3);
    } else if (s.startsWith('<!')) {
      const subsetStart = s.indexOf('[');
      const close = s.indexOf('>');
      if (subsetStart >= 0 && (close < 0 || subsetStart < close)) {
        const subsetEnd = s.indexOf(']', subsetStart);
        if (subsetEnd < 0) return null;
        const tagEnd = s.indexOf('>', subsetEnd);
        if (tagEnd < 0) return null;
        s = s.slice(tagEnd + 1);
      } else {
        if (close < 0) return null;
        s = s.slice(close + 1);
      }
    } else {
      break;
    }
  }
  const m = /^<([A-Za-z_][\w.:-]*)/.exec(s);
  return m ? m[1] : null;
}

export default {
  name: 'ampcs-parser',
  version: '1.0.0',
  author: 'Ryan Goetz',
  parseDictionary(commandDictionaryXML: string): {
    commandDictionary?: CommandDictionary;
    channelDictionary?: ChannelDictionary;
    parameterDictionary?: ParameterDictionary;
  } {
    const rootName = extractRootElementName(commandDictionaryXML);
    if (rootName === DictionaryHeaders.command_dictionary) {
      return { commandDictionary: ampcs.parse(commandDictionaryXML, null, { ignoreComment: true }) };
    }
    if (rootName === DictionaryHeaders.channel_dictionary) {
      return { channelDictionary: ampcs.parseChannelDictionary(commandDictionaryXML, null, { ignoreComment: true }) };
    }
    if (rootName === DictionaryHeaders.parameter_dictionary) {
      return { parameterDictionary: ampcs.parseParameterDictionary(commandDictionaryXML) };
    }
    throw new Error(`POST /dictionary: Unsupported dictionary`);
  },
};
