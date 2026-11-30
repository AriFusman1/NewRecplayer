import type { IcdSourcesConfig, SourceClass } from '../api/types';

/** The ICD being written from a sources jar, as the form edits it. */
export interface IcdDraft {
  id: string;
  name: string;
  byteOrder: 'BIG_ENDIAN' | 'LITTLE_ENDIAN';
  headerClass: string;
  opcodeField: string;
  /** '' = no length field. */
  lengthField: string;
  lengthIncludesHeader: boolean;
  /** Message class → its opcode as typed ("0x01", "17"); a class without one is not a message. */
  opcodes: Record<string, string>;
  /** Root keys of a saved ICD the form does not edit (description, bitOrder ...), kept as they are. */
  extra: Record<string, unknown>;
  /** Header keys the form does not edit (lengthUnit, maxMessageBytes). */
  headerExtra: Record<string, unknown>;
  /** A saved message's own name and description, by class. */
  messageExtra: Record<string, { name?: string; description?: string }>;
}

export const EMPTY_DRAFT: IcdDraft = {
  id: '', name: '', byteOrder: 'BIG_ENDIAN', headerClass: '', opcodeField: '', lengthField: '', lengthIncludesHeader: true,
  opcodes: {}, extra: {}, headerExtra: {}, messageExtra: {},
};

/** "0x1F" or "31" → 31; null when it is neither. */
export function parseOpcode(text: string): number | null {
  const trimmed = text.trim();
  if (/^0x[0-9a-f]+$/i.test(trimmed)) return parseInt(trimmed.slice(2), 16);
  if (/^\d+$/.test(trimmed)) return Number(trimmed);
  return null;
}

/** The classes whose opcode is typed but not a number, or used by another class too. */
export function badOpcodes(opcodes: Record<string, string>): Set<string> {
  const bad = new Set<string>();
  const byValue = new Map<number, string>();

  for (const [className, text] of Object.entries(opcodes)) {
    if (!text.trim()) continue;
    const value = parseOpcode(text);

    if (value === null) {
      bad.add(className);
      continue;
    }
    const other = byValue.get(value);
    if (other) {
      bad.add(className);
      bad.add(other);
    } else {
      byValue.set(value, className);
    }
  }
  return bad;
}

/** The header class to start with: a @BinaryData class named like "header", else none. */
export function guessHeader(classes: SourceClass[]): string {
  return classes.find((one) => !one.isEnum && one.binaryData && /header/i.test(one.name))?.name ?? '';
}

/** The converter's config: the form's values, the saved ICD's other keys, and the messages in opcode order. */
export function configOf(draft: IcdDraft): IcdSourcesConfig {
  const messages = Object.entries(draft.opcodes)
    .filter(([className, text]) => text.trim() !== '' && className !== draft.headerClass)
    .sort(([, left], [, right]) => (parseOpcode(left) ?? 0) - (parseOpcode(right) ?? 0))
    .map(([className, text]) => ({ opcode: text.trim(), class: className, ...draft.messageExtra[className] }));
  const header: IcdSourcesConfig['header'] = { ...draft.headerExtra, class: draft.headerClass, opcodeField: draft.opcodeField,
    lengthIncludesHeader: draft.lengthIncludesHeader };
  if (draft.lengthField) header.lengthField = draft.lengthField;
  return { ...draft.extra, id: draft.id.trim(), name: draft.name.trim(), byteOrder: draft.byteOrder, header, messages };
}

/**
 * A saved annotation-style ICD as a starting draft for a new version of the jar: its id, name, header choices and the
 * opcodes of the classes the jar still has. `missing` lists its message classes the jar no longer has.
 */
export function draftFromSaved(saved: Record<string, unknown>, classNames: string[]): { draft: IcdDraft; missing: string[] } {
  const { id, name, byteOrder, header, messages, format: _format, classes: _classes, enums: _enums, $schema: _schema, ...extra } = saved;
  const headerNode = (header ?? {}) as Record<string, unknown>;
  const { class: headerClass, opcodeField, lengthField, lengthIncludesHeader, ...headerExtra } = headerNode;
  const opcodes: Record<string, string> = {};
  const messageExtra: IcdDraft['messageExtra'] = {};
  const missing: string[] = [];

  for (const message of (Array.isArray(messages) ? messages : []) as Record<string, unknown>[]) {
    const className = String(message.class ?? '');
    if (!classNames.includes(className)) {
      missing.push(className);
      continue;
    }
    opcodes[className] = String(message.opcode ?? '');
    const own: { name?: string; description?: string } = {};
    if (typeof message.name === 'string') own.name = message.name;
    if (typeof message.description === 'string') own.description = message.description;
    if (own.name || own.description) messageExtra[className] = own;
  }
  return {
    draft: {
      id: String(id ?? ''), name: String(name ?? ''), byteOrder: byteOrder === 'LITTLE_ENDIAN' ? 'LITTLE_ENDIAN' : 'BIG_ENDIAN',
      headerClass: classNames.includes(String(headerClass ?? '')) ? String(headerClass) : '',
      opcodeField: String(opcodeField ?? ''), lengthField: String(lengthField ?? ''), lengthIncludesHeader: lengthIncludesHeader !== false,
      opcodes, extra, headerExtra, messageExtra,
    },
    missing,
  };
}

/** A file's bytes as base64 (no "data:" prefix). */
export function fileToBase64(file: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result).replace(/^data:[^,]*,/, ''));
    reader.onerror = () => reject(reader.error);
    reader.readAsDataURL(file);
  });
}
