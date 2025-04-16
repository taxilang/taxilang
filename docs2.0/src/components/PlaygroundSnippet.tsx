import React, {useEffect, useState} from 'react';
import {PlayIcon} from "@heroicons/react/20/solid";
import * as pako from 'pako';
import axios from 'axios';
import {XMarkIcon} from "@heroicons/react/24/solid";
import TextareaAutosize from 'react-textarea-autosize';
import {
  Accordion,
  AccordionContent,
  AccordionItem,
  AccordionTrigger,
} from "@/components/Accordion"

const PanelHeader: React.FC<{
  headerText: string;
  showCloseButton: boolean;
  onClose?: () => void;
}> = ({headerText, showCloseButton, onClose}) => (
  <div className='text-sm font-bold flex mb-2'>
    <span>{headerText}</span>
    <div className={'grow'}></div>
    {showCloseButton && onClose && (
      <button onClick={onClose} className={'font-medium flex align-middle text-xs'}>
        Close&nbsp;
        <XMarkIcon className={'w-[16px]'}></XMarkIcon>
      </button>
    )}
  </div>
);

const PlaygroundSnippet: React.FC<StubQueryDisplayProps> = ({scenario, displayQuery, displaySchema}) => {
  const [query, setQuery] = useState<string>(scenario.query || '');
  const [schema, setSchema] = useState<string>(scenario.schema || '');
  const [embeddingUrl, setEmbeddingUrl] = useState<string>('https://playground.taxilang.org');
  const [queryResult, setQueryResult] = useState<string>(null);
  const [isLoading, setIsLoading] = useState<boolean>(false);
  const [error, setError] = useState<string | null>(null);

  const shouldDisplayQuery = displayQuery ?? true;
  const shouldDisplaySchema = displaySchema ?? false;

  const playgroundUrl = "https://playground.taxilang.org"

  useEffect(() => {
    const updatedMessage = {...scenario, query, schema};
    const newUrl = getEmbeddingUrl(updatedMessage);
    setEmbeddingUrl(newUrl);
  }, [query, schema, scenario]);

  const getEmbeddingUrl = (query: StubQueryMessage): string => {
    const deflated = pako.gzip(JSON.stringify(query));
    const base64Encoded = btoa(String.fromCharCode.apply(null, deflated))
    return `https://playground.taxilang.org/#pako:${base64Encoded}`
  }

  const handleQueryChange = (event: React.ChangeEvent<HTMLTextAreaElement>) => {
    const newQuery = event.target.value;
    setQuery(newQuery);
  };

  const handleSchemaChange = (event: React.ChangeEvent<HTMLTextAreaElement>) => {
    const newSchema = event.target.value;
    setSchema(newSchema);
  };

  const submitQuery = async () => {
    setIsLoading(true);
    setError(null);
    setQueryResult(null)
    const updatedMessage = {...scenario, query, schema};

    try {
      const response = await axios.post(`${playgroundUrl}/api/query`, updatedMessage);
      console.log('Server response:', response.data);
      setQueryResult(JSON.stringify(response.data, null, 2));
    } catch (err) {
      const errDetails = err.response?.data?.message ?? err.message;
      setError(`An error occurred while running the query:
${errDetails}`);
      console.error('Error running query:', err);
    } finally {
      setIsLoading(false);
    }
  };

  const bothPanelsVisible = shouldDisplaySchema && shouldDisplayQuery;

  return (
    <div className="bg-slate-800 rounded-lg p-4 text-slate-300 not-prose shadow-md shadow-sky-300/20 ring-sky-300/50 ring-1">
      {shouldDisplaySchema && (
        <>
          <Accordion type="single" collapsible>
            <AccordionItem value="item-1">
              <AccordionTrigger>Schema (Click to expand)</AccordionTrigger>
              <AccordionContent>
                <TextareaAutosize
                  spellCheck={false}
                  autoCapitalize='off'
                  autoCorrect='off'
                  className="w-full py-2 rounded-md focus:outline-none bg-transparent font-mono text-sm mb-4"
                  value={schema}
                  onChange={handleSchemaChange}
                  placeholder="Enter schema here"
                ></TextareaAutosize>
              </AccordionContent>
            </AccordionItem>
          </Accordion>

        </>
      )}
      {shouldDisplayQuery && (
        <>
          {bothPanelsVisible && <PanelHeader headerText="Query" showCloseButton={false}/>}
          <TextareaAutosize
            spellCheck={false}
            autoCapitalize='off'
            autoCorrect='off'
            className="w-full py-2 rounded-md focus:outline-none bg-transparent font-mono text-sm"
            value={query}
            onChange={handleQueryChange}
            placeholder="Enter query here"
          ></TextareaAutosize>
        </>
      )}
      <div className='flex justify-end text-xs text-slate-300 mt-2'>
        <span>Play with this snippet by editing it here, or&nbsp;</span>
        <a className='underline hover:text-slate-900 mr-4' href={embeddingUrl} target='_blank'>edit it on Taxi
          Playground</a>
        <button className='flex align-middle text-sky-600 hover:text-sky-700 font-medium text-sm' onClick={submitQuery}>
          <span className='mr-1'>Run</span><PlayIcon className={'w-[20px]'}></PlayIcon></button>
      </div>
      {queryResult && (
        <div className={'flex flex-col border-t border-t-slate-400 mt-4 pt-4'}>
          <PanelHeader
            headerText="Result"
            showCloseButton={true}
            onClose={() => setQueryResult(null)}
          />
          <pre className='text-sm m-0 py-2 rounded-xs'>{queryResult}</pre>
        </div>
      )}
      {error && (
        <div className={'flex flex-col border-t border-t-slate-400 mt-4 pt-4'}>
          <PanelHeader
            headerText="Query failed"
            showCloseButton={true}
            onClose={() => setError(null)}
          />
          <span className='text-sm m-0 py-2 rounded-xs'>{error}</span>
        </div>
      )}
    </div>
  );
};

export interface StubQueryDisplayProps {
  scenario: StubQueryMessage;
  displayQuery?: boolean
  displaySchema?: boolean
}

export interface StubQueryMessage {
  schema: string;
  query?: string;
  parameters?: { [index: string]: any };
  stubs?: OperationStub[];
  expectedJson?: string | null;
}

export interface OperationStub {
  operationName: string;
  response: string;
}

export default PlaygroundSnippet;
