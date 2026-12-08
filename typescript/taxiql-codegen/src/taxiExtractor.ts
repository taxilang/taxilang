import fs from 'fs';
import path from 'path';

export interface ExtractedQuery {
   /** The query: the string the template literal evaluates to, which is what taxiQl() is passed */
   content: string
   /** Where the query starts, as path:line:column (1-based), for error messages */
   location: string
}

// A template literal, allowing escaped backticks inside it
const TAXIQL_CALL = /taxiQl\s*\(\s*`((?:\\[\s\S]|[^`\\])*)`\s*\)/g;

/**
 * Reads the queries from each file: the taxiQl(`...`) calls in JavaScript and TypeScript files,
 * and the whole of a .taxi or .taxiql file.
 */
export default async function taxiExtractor(filePaths: string[]): Promise<ExtractedQuery[]> {
   const queries: ExtractedQuery[] = [];
   for (const filePath of filePaths) {
      const content = await fs.promises.readFile(filePath, 'utf8');
      const displayPath = path.relative(process.cwd(), path.resolve(filePath)).split(path.sep).join('/');
      if (/\.(js|jsx|ts|tsx|mjs|cjs|mts|cts)$/i.test(filePath)) {
         for (const match of content.matchAll(TAXIQL_CALL)) {
            const start = match.index! + match[0].indexOf('`') + 1;
            const location = `${displayPath}:${position(content, start)}`;
            if (/(^|[^\\])\$\{/.test(match[1])) {
               console.warn(`${location}: skipped a taxiQl() query containing \${...}. Queries must be plain strings to be typed.`);
               continue;
            }
            queries.push({content: templateLiteralValue(match[1]), location});
         }
      } else if (/\.(taxi|taxiql)$/i.test(filePath)) {
         queries.push({content, location: `${displayPath}:1:1`});
      }
   }
   return queries;
}

/** line:column (1-based) of an offset in some text */
function position(text: string, offset: number): string {
   const before = text.slice(0, offset);
   const line = before.split('\n').length;
   const column = offset - before.lastIndexOf('\n');
   return `${line}:${column}`;
}

const SIMPLE_ESCAPES: Record<string, string> = {n: '\n', t: '\t', r: '\r', b: '\b', f: '\f', v: '\v', '0': '\0'};

/** The string a template literal (without ${...}) evaluates to, from its source text */
function templateLiteralValue(raw: string): string {
   return raw
      .replace(/\r\n?/g, '\n') // Line endings in a template literal are normalised to \n
      .replace(/\\(u\{[0-9a-fA-F]+\}|u[0-9a-fA-F]{4}|x[0-9a-fA-F]{2}|\n|[\s\S])/g, (_, escape: string) => {
         if (escape === '\n') return ''; // A line continuation
         if (escape.startsWith('u{')) return String.fromCodePoint(parseInt(escape.slice(2, -1), 16));
         if (escape.length > 1) return String.fromCharCode(parseInt(escape.slice(1), 16));
         return SIMPLE_ESCAPES[escape] ?? escape;
      });
}
