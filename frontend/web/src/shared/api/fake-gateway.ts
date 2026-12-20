/** Test double for the backend: answers every request with the Response made by `answer`. */
export class FakeGateway {
  readonly requests: Request[] = [];

  constructor(private readonly answer: () => Response) {}

  readonly fetch = async (input: Request): Promise<Response> => {
    this.requests.push(input);
    return this.answer();
  };
}
