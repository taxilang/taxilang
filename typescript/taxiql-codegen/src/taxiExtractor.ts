import fs from 'fs';
import path from 'path';

export interface ExtractedQuery {
   /** The query, exactly as written between the backticks */
   content: string
   /** Where the query starts, as path:line:column (1-based), for error messages */
   location: string
}

const TAXIQL_CALL = /taxiQl\s*\(\s*`([\s\S]*?)`\s*\)/g;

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
            queries.push({content: match[1], location: `${displayPath}:${position(content, start)}`});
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
